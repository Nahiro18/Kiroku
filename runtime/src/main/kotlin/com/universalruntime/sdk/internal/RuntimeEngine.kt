package com.universalruntime.sdk.internal

import android.content.Context
import android.util.Log
import com.universalruntime.adapter.ResolvedArtifact
import com.universalruntime.adapter.UpstreamArtifactStore
import com.universalruntime.adapter.UpstreamHost
import com.universalruntime.core.contract.UpstreamApi
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.ArtifactInfo
import com.universalruntime.core.model.Capabilities
import com.universalruntime.core.model.RuntimeInfo
import com.universalruntime.sdk.RuntimeConfig
import com.universalruntime.sdk.RuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Owns the loaded upstream host, the artifact lifecycle and the dispatch of blocking upstream calls
 * onto worker threads.
 *
 * No JSON, IPC, socket or byte forwarding exists in this path: the SDK invokes the upstream Kotlin
 * object reflectively inside the host app's process, on a worker thread, and hands the resulting
 * collections straight to the model converters.
 */
internal class RuntimeEngine(
    private val context: Context,
    private val config: RuntimeConfig,
) {

    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.Disconnected)
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    private val connectMutex = Mutex()
    private val callMutex = Mutex()

    @Volatile
    private var host: UpstreamHost? = null

    @Volatile
    private var info: RuntimeInfo? = null

    @Volatile
    private var loadedArtifact: ResolvedArtifact? = null

    private val activeTokens = ConcurrentHashMap.newKeySet<String>()

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "universal-runtime-call").apply { isDaemon = true }
    }

    val capabilities: Capabilities get() = host?.capabilities ?: Capabilities.NONE

    fun runtimeInfo(): RuntimeInfo? = info

    fun artifact(): ResolvedArtifact? = loadedArtifact

    fun connectedHost(): UpstreamHost =
        host ?: throw RuntimeFailure.NotConnected()

    suspend fun connect(): RuntimeInfo = connectMutex.withLock {
        host?.let { return info ?: error("runtime reported connected without info") }

        try {
            withContext(Dispatchers.IO) {
                _state.value = RuntimeState.Preparing("Resolving upstream artifact")
                val store = UpstreamArtifactStore(context, config.artifact)
                val resolved = store.resolve(
                    policy = config.artifactPolicy,
                    localFile = config.localArtifact,
                ) { downloaded, total ->
                    _state.value = RuntimeState.Preparing(
                        stage = "Downloading upstream runtime ${config.artifact.tag}",
                        progress = if (total > 0) (downloaded.toFloat() / total.toFloat()) else null,
                    )
                }

                _state.value = RuntimeState.LoadingHost
                val loaded = UpstreamHost.load(context, resolved, config.logger)
                try {
                    loaded.initialize(context, buildSettings())
                } catch (t: Throwable) {
                    loaded.close()
                    throw t
                }

                host = loaded
                loadedArtifact = resolved

                val runtimeInfo = RuntimeInfo(
                    artifact = ArtifactInfo(
                        tag = resolved.tag,
                        source = resolved.origin.name,
                        sha256 = resolved.sha256,
                        sizeBytes = resolved.sizeBytes,
                        packageName = resolved.packageName,
                        versionName = resolved.versionName,
                        versionCode = resolved.versionCode,
                    ),
                    hostClass = UpstreamApi.HOST_CLASS,
                    hostMethodCount = loaded.declaredMethodCount,
                    capabilities = loaded.capabilities,
                )
                info = runtimeInfo
                _state.value = RuntimeState.Ready(runtimeInfo)
                runtimeInfo
            }
        } catch (f: RuntimeFailure) {
            _state.value = RuntimeState.Failed(f)
            throw f
        } catch (t: Throwable) {
            val failure = RuntimeFailure.HostLoadFailed(
                "Could not initialise the upstream runtime: ${t.message}",
                t,
            )
            _state.value = RuntimeState.Failed(failure)
            throw failure
        }
    }

    /**
     * Reloads the runtime from the previously verified artifact version kept on disk.
     * Fails when no older verified artifact exists.
     */
    suspend fun rollback(): RuntimeInfo = connectMutex.withLock {
        withContext(Dispatchers.IO) {
            val store = UpstreamArtifactStore(context, config.artifact)
            val currentTag = loadedArtifact?.tag.orEmpty()
            val candidate = store.rollbackCandidate(currentTag)
                ?: throw RuntimeFailure.ArtifactUnavailable(
                    "No previously verified upstream artifact is available for rollback.",
                )

            disconnectInternal()

            _state.value = RuntimeState.LoadingHost
            val loaded = UpstreamHost.load(context, candidate, config.logger)
            try {
                loaded.initialize(context, buildSettings())
            } catch (t: Throwable) {
                loaded.close()
                throw t
            }
            host = loaded
            loadedArtifact = candidate
            val runtimeInfo = RuntimeInfo(
                artifact = ArtifactInfo(
                    tag = candidate.tag,
                    source = candidate.origin.name,
                    sha256 = candidate.sha256,
                    sizeBytes = candidate.sizeBytes,
                    packageName = candidate.packageName,
                    versionName = candidate.versionName,
                    versionCode = candidate.versionCode,
                ),
                hostClass = UpstreamApi.HOST_CLASS,
                hostMethodCount = loaded.declaredMethodCount,
                capabilities = loaded.capabilities,
            )
            info = runtimeInfo
            _state.value = RuntimeState.Ready(runtimeInfo)
            runtimeInfo
        }
    }

    fun disconnect() {
        disconnectInternal()
        _state.value = RuntimeState.Disconnected
    }

    fun shutdown() {
        disconnect()
        executor.shutdownNow()
    }

    private fun disconnectInternal() {
        activeTokens.forEach { token -> runCatching { host?.cancelRequest(token) } }
        activeTokens.clear()
        host?.close()
        host = null
        info = null
        loadedArtifact = null
    }

    private fun buildSettings(): Map<String, Any?> {
        val settings = config.hostSettings.toMutableMap()
        config.externalExtensionsRoot?.let { settings["aniyomiExtensionsPath"] = it.absolutePath }
        return settings
    }

    // ------------------------------------------------------------------ calls

    /** Token + upstream `parameters` map for one call. */
    class CallScope internal constructor(
        val token: String,
        val parameters: MutableMap<String, Any?>,
    )

    fun newRequestToken(): String {
        val token = UUID.randomUUID().toString()
        activeTokens.add(token)
        return token
    }

    fun releaseToken(token: String) {
        activeTokens.remove(token)
    }

    fun cancelRequest(token: String): Boolean {
        activeTokens.remove(token)
        val cancelled = host?.cancelRequest(token) ?: false
        return cancelled
    }

    /** Cancels every in-flight upstream request. */
    fun cancelAll() {
        val tokens = activeTokens.toList()
        activeTokens.clear()
        val current = host
        tokens.forEach { token -> runCatching { current?.cancelRequest(token) } }
    }

    /**
     * Runs one upstream call and converts its result.
     *
     * The call is executed on a worker thread and bridged back to the calling coroutine. Cancelling
     * the coroutine asks upstream to cancel the matching request token, so long searches and
     * extractions stop instead of running to completion in the background.
     */
    suspend fun <T> execute(
        method: String,
        parameterCount: Int,
        buildArgs: (CallScope) -> Array<Any?>,
        parse: (Any?) -> T,
    ): T {
        val current = connectedHost()
        if (config.serializeCalls) {
            return callMutex.withLock { executeInternal(current, method, parameterCount, buildArgs, parse) }
        }
        return executeInternal(current, method, parameterCount, buildArgs, parse)
    }

    private suspend fun <T> executeInternal(
        current: UpstreamHost,
        method: String,
        parameterCount: Int,
        buildArgs: (CallScope) -> Array<Any?>,
        parse: (Any?) -> T,
    ): T {
        val token = newRequestToken()
        val scope = CallScope(token, mutableMapOf("token" to token))
        val args = buildArgs(scope)
        try {
            val raw = awaitBlocking(token) { current.invoke(method, parameterCount, *args) }
            return parse(raw)
        } catch (e: CancellationException) {
            current.cancelRequest(token)
            throw e
        } catch (f: RuntimeFailure) {
            throw f
        } catch (t: Throwable) {
            throw RuntimeFailure.UpstreamCallFailed(method, t.message ?: t.toString(), t)
        } finally {
            releaseToken(token)
        }
    }

    /**
     * Runs a blocking upstream streaming call (one that takes a Kotlin callback) on a worker thread.
     * Links are delivered to [onLink] as upstream emits them.
     */
    suspend fun stream(
        token: String,
        method: String,
        parameterCount: Int,
        buildArgs: (CallScope, Any) -> Array<Any?>,
        onLink: (Map<String, Any?>) -> Unit,
    ) {
        val current = connectedHost()
        val scope = CallScope(token, mutableMapOf("token" to token))
        try {
            withContext(Dispatchers.IO) {
                current.invokeStreaming(
                    methodName = method,
                    parameterCount = parameterCount,
                    buildArgs = { callback -> buildArgs(scope, callback) },
                    onLink = onLink,
                )
            }
        } catch (e: CancellationException) {
            current.cancelRequest(token)
            throw e
        } catch (f: RuntimeFailure) {
            throw f
        } catch (t: Throwable) {
            throw RuntimeFailure.UpstreamCallFailed(method, t.message ?: t.toString(), t)
        } finally {
            releaseToken(token)
        }
    }

    private suspend fun <T> awaitBlocking(token: String, block: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            val future: Future<*> = executor.submit {
                try {
                    val result = block()
                    if (continuation.isActive) continuation.resume(result)
                } catch (t: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(t)
                }
            }
            continuation.invokeOnCancellation {
                runCatching { host?.cancelRequest(token) }
                future.cancel(true)
            }
        }

    internal fun log(message: String) {
        Log.d("UniversalRuntime", message)
    }
}
