package com.universalruntime.adapter

import android.content.Context
import android.util.Log
import com.universalruntime.core.contract.RequiredUpstreamCall
import com.universalruntime.core.contract.UpstreamApi
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.Capabilities
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

data class RuntimeLog(
    val level: String,
    val tag: String,
    val message: String,
)

/**
 * Reflection target required by the upstream host.
 *
 * The upstream `Logger.setLogCallback(callback, Method)` signature expects an arbitrary object and a
 * `Method` on it taking `(String level, String tag, String message)`. The class/method name must stay
 * stable for ProGuard (see consumer-rules.pro).
 */
class UpstreamLogForwarder internal constructor(private val sink: (RuntimeLog) -> Unit) {
    fun logFromHost(level: String, tag: String, message: String) {
        sink(RuntimeLog(level, tag, message))
    }
}

/**
 * A loaded upstream runtime host.
 *
 * Everything below this class is the *actual* upstream implementation, executed reflectively in this
 * process. The adapter adds no extension logic of its own: it resolves the upstream methods, forwards
 * arguments, unwraps upstream exceptions and reports which calls the loaded version actually has.
 */
class UpstreamHost private constructor(
    private val loaded: UpstreamRuntimeLoader.LoadedUpstream,
    val artifactSha256: String,
    private val logSink: ((RuntimeLog) -> Unit)?,
) : AutoCloseable {

    private val methodCache = ConcurrentHashMap<String, Method>()

    /** Every public method on the loaded upstream class, keyed by `name/parameterCount`. */
    val publicMethods: Set<String> = loaded.bridgeClass.methods
        .filter { !it.declaringClass.name.startsWith("java.") }
        .map { key(it.name, it.parameterTypes.size) }
        .toSet()

    val capabilities: Capabilities = Capabilities(
        aniyomi = hasCalls(
            "getInstalledAnimeExtensions/2",
            "getInstalledMangaExtensions/2",
            "aniyomiSearch/7",
            "aniyomiGetDetail/5",
            "aniyomiGetVideoList/5",
        ),
        aniyomiFilters = hasCall("aniyomiGetFilterList/3"),
        aniyomiPreferences = hasCalls("aniyomiGetPreference/3", "aniyomiSavePreference/5"),
        aniyomiImageBytes = hasCall("aniyomiGetImageBytes/4"),
        aniyomiHttpServerControl = hasCall("aniyomiStopHttpServer/3"),
        aniyomiStreaming = hasCall("aniyomiGetVideoListStream/5"),
        cloudStream = hasCalls("csGetRegisteredProviders/0", "csSearch/5", "csGetVideoList/4"),
        cloudStreamStreaming = hasCall("csGetVideoListStream/5"),
        kotatsu = hasCall("kotatsuLoadExtensions/2"),
        cancellation = hasCall("cancelRequest/1"),
        shutdown = hasCall("shutdown/0"),
    )

    val declaredMethodCount: Int = loaded.bridgeClass.declaredMethods.size

    fun hasCall(key: String): Boolean = key in publicMethods

    private fun hasCalls(vararg keys: String): Boolean = keys.all { it in publicMethods }

    /** Upstream calls this SDK requires but that the loaded artifact does not provide. */
    fun missingRequiredCalls(required: List<RequiredUpstreamCall> = UpstreamApi.requiredCalls): List<String> =
        required
            .filter { it.required }
            .map { key(it.method, it.parameterCount) }
            .filterNot { it in publicMethods }

    /**
     * Invokes an upstream static method.
     *
     * The method is resolved once per `name/parameterCount` and cached, so steady-state calls cost one
     * cached `Method.invoke` (no per-call lookup and no serialisation).
     */
    fun invoke(methodName: String, parameterCount: Int, vararg args: Any?): Any? {
        if (args.size != parameterCount) {
            throw IllegalArgumentException(
                "Argument count mismatch for $methodName: expected $parameterCount, got ${args.size}",
            )
        }
        val method = resolve(methodName, parameterCount)
        return try {
            method.invoke(loaded.bridgeInstance, *args)
        } catch (e: InvocationTargetException) {
            val target = e.targetException ?: e
            throw RuntimeFailure.UpstreamCallFailed(methodName, target.message ?: target.toString(), target)
        } catch (e: Throwable) {
            throw RuntimeFailure.UpstreamCallFailed(methodName, e.message ?: e.toString(), e)
        }
    }

    /** Invokes an optional call and returns `null` when the loaded artifact does not expose it. */
    fun invokeIfPresent(methodName: String, parameterCount: Int, vararg args: Any?): Any? {
        if (!hasCall(key(methodName, parameterCount))) return null
        return invoke(methodName, parameterCount, *args)
    }

    /**
     * Invokes an upstream streaming extraction method that takes a `(Map) -> Unit` callback.
     *
     * Upstream declares that parameter as Kotlin's `Function1` loaded from its own class loader, so a
     * dynamic proxy implementing *that* interface is required (the same technique the upstream Flutter
     * plugin uses). Each extracted link is delivered to [onLink] as soon as the upstream extractor emits
     * it; no intermediate buffering or serialisation happens in the SDK.
     */
    fun invokeStreaming(
        methodName: String,
        parameterCount: Int,
        buildArgs: (callback: Any) -> Array<Any?>,
        onLink: (Map<String, Any?>) -> Unit,
    ) {
        val loader = loaded.classLoader
        val function1 = loader.loadClass("kotlin.jvm.functions.Function1")
        val unitClass = loader.loadClass("kotlin.Unit")
        val unitInstance = unitClass.getField("INSTANCE").get(null)
        val active = java.util.concurrent.atomic.AtomicBoolean(true)

        val proxy = java.lang.reflect.Proxy.newProxyInstance(
            loader,
            arrayOf(function1),
            java.lang.reflect.InvocationHandler { _, method, args ->
                if (method?.name == "invoke" && active.get()) {
                    @Suppress("UNCHECKED_CAST")
                    val payload = args?.getOrNull(0) as? Map<String, Any?>
                    if (payload != null) {
                        try {
                            onLink(payload)
                        } catch (t: Throwable) {
                            Log.w(TAG, "Streaming link consumer threw: ${t.message}")
                        }
                    }
                    unitInstance
                } else {
                    null
                }
            },
        )

        try {
            invoke(methodName, parameterCount, *buildArgs(proxy))
        } finally {
            active.set(false)
        }
    }

    fun initialize(context: Context, settings: Map<String, Any?>?) {
        invoke("initialize", 2, context.applicationContext, settings)
    }

    fun shutdown() {
        if (capabilities.shutdown) {
            runCatching { invoke("shutdown", 0) }
                .onFailure { Log.w(TAG, "Upstream shutdown failed: ${it.message}") }
        }
    }

    fun cancelRequest(token: String): Boolean = try {
        (invokeIfPresent("cancelRequest", 1, token) as? Boolean) ?: false
    } catch (e: Throwable) {
        Log.w(TAG, "cancelRequest($token) failed: ${e.message}")
        false
    }

    override fun close() {
        shutdown()
    }

    private fun resolve(methodName: String, parameterCount: Int): Method {
        val k = key(methodName, parameterCount)
        methodCache[k]?.let { return it }
        val method = loaded.bridgeClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == parameterCount
        } ?: throw RuntimeFailure.UnsupportedCapability(
            "Upstream runtime ${artifactSha256.take(12)} has no '$methodName' taking $parameterCount argument(s). " +
                "This version of the upstream bridge does not expose that capability.",
        )
        method.isAccessible = true
        methodCache[k] = method
        return method
    }

    companion object {
        private const val TAG = "UpstreamHost"

        fun load(
            context: Context,
            artifact: ResolvedArtifact,
            logSink: ((RuntimeLog) -> Unit)? = null,
        ): UpstreamHost {
            val loaded = try {
                UpstreamRuntimeLoader.load(
                    context = context,
                    apkFile = artifact.file,
                    artifactSha256 = artifact.sha256,
                    hostClassName = UpstreamApi.HOST_CLASS,
                )
            } catch (t: Throwable) {
                throw RuntimeFailure.HostLoadFailed(
                    "Failed to load the upstream runtime from ${artifact.file.name}: ${t.message}",
                    t,
                )
            }

            val host = UpstreamHost(loaded, artifact.sha256, logSink)

            val missing = host.missingRequiredCalls()
            if (missing.isNotEmpty()) {
                throw RuntimeFailure.IncompatibleUpstream(
                    buildString {
                        append("The loaded upstream runtime (${artifact.tag}) is missing ")
                        append(missing.size)
                        append(" call(s) this SDK requires: ")
                        append(missing.joinToString())
                        append(". Run :upstream-sync to review the API change, or pin an older upstream version.")
                    },
                    missing,
                )
            }

            if (logSink != null) {
                host.registerLogger()
            }
            return host
        }

        private fun key(name: String, parameterCount: Int) = "$name/$parameterCount"
    }

    private fun registerLogger() {
        try {
            val loggerClass = loaded.classLoader.loadClass(UpstreamApi.LOGGER_CLASS)
            val setLogCallback = loggerClass.getMethod(
                "setLogCallback",
                Any::class.java,
                Method::class.java,
            )
            val forwarder = UpstreamLogForwarder { logSink?.invoke(it) }
            val method = UpstreamLogForwarder::class.java.getMethod(
                "logFromHost",
                String::class.java,
                String::class.java,
                String::class.java,
            )
            setLogCallback.invoke(null, forwarder, method)
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register the upstream log callback: ${t.message}")
        }
    }
}
