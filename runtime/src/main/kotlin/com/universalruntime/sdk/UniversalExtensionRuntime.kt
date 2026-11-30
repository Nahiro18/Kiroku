package com.universalruntime.sdk

import android.content.Context
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.Capabilities
import com.universalruntime.core.model.RuntimeInfo
import com.universalruntime.sdk.internal.RuntimeEngine
import kotlinx.coroutines.flow.StateFlow

/**
 * Kotlin entry point for the upstream AnymeXExtensionRuntimeBridge runtime.
 *
 * The runtime work — DEX loading, Injekt wiring, extension loading, extractors, source resolution — is
 * performed by the unmodified upstream artifact. This class only translates Kotlin calls into upstream
 * calls and upstream maps into typed models.
 *
 * Typical use:
 * ```
 * val runtime = UniversalExtensionRuntime.create(context)
 * runtime.connect()
 * val sources = runtime.extensions.installed(ExtensionKind.ANIME)
 * val results = runtime.anime.search(sources.first(), "one piece")
 * val details = runtime.anime.details(sources.first(), results.items.first())
 * val videos = runtime.anime.videoList(sources.first(), details.episodes.first())
 * // hand videos[i].url + videos[i].headers to ExoPlayer/Media3 directly
 * ```
 *
 * One instance per process is recommended: the upstream host is loaded once per class loader, and two
 * instances would create two independent copies of the runtime.
 */
class UniversalExtensionRuntime private constructor(
    internal val appContext: Context,
    internal val config: RuntimeConfig,
    internal val engine: RuntimeEngine,
) : AutoCloseable {

    /** Observable connection lifecycle. */
    val state: StateFlow<RuntimeState> get() = engine.state

    /** Version/artifact details of the loaded upstream runtime, or `null` before connecting. */
    val info: RuntimeInfo? get() = engine.runtimeInfo()

    /** Upstream calls available in the loaded artifact. */
    val capabilities: Capabilities get() = engine.capabilities

    val extensions: ExtensionsApi = ExtensionsApi(this)
    val anime: AnimeApi = AnimeApi(this)
    val manga: MangaApi = MangaApi(this)
    val cloudStream: CloudStreamApi = CloudStreamApi(this)
    val kotatsu: KotatsuApi = KotatsuApi(this)

    /**
     * Loads and initializes the upstream runtime. Safe to call more than once; subsequent calls return
     * the already loaded runtime.
     *
     * @throws RuntimeFailure.ArtifactUnavailable when the APK cannot be obtained
     * @throws RuntimeFailure.ArtifactVerificationFailed when its checksum does not match the pin
     * @throws RuntimeFailure.HostLoadFailed when the upstream host cannot be loaded
     * @throws RuntimeFailure.IncompatibleUpstream when the artifact lacks calls this SDK requires
     */
    suspend fun connect(): RuntimeInfo = engine.connect()

    /** Reloads the previous, still-verified upstream artifact (see [upstream/rollback]). */
    suspend fun rollback(): RuntimeInfo = engine.rollback()

    fun disconnect() = engine.disconnect()

    /** Cancels every in-flight upstream request (searches, extractions). */
    fun cancelAll() = engine.cancelAll()

    override fun close() = engine.shutdown()

    internal fun requireCapability(available: Boolean, capability: String, detail: String) {
        if (!available) {
            val tag = info?.artifact?.tag ?: "not connected"
            throw RuntimeFailure.UnsupportedCapability(
                "Upstream runtime ($tag) does not expose $capability. $detail",
            )
        }
    }

    companion object {
        /** Version of this compatibility layer (not of the upstream runtime). */
        const val VERSION: String = "1.0.0"

        const val UPSTREAM_REPOSITORY: String = "https://github.com/RyanYuuki/AnymeXExtensionRuntimeBridge"

        @Volatile
        private var sharedInstance: UniversalExtensionRuntime? = null

        fun create(context: Context, config: RuntimeConfig = RuntimeConfig()): UniversalExtensionRuntime {
            val app = context.applicationContext
            return UniversalExtensionRuntime(app, config, RuntimeEngine(app, config))
        }

        /**
         * Process-wide instance. Prefer this in production so the upstream runtime is loaded once;
         * an application is expected to create it in `Application.onCreate` and connect on demand.
         */
        @Synchronized
        fun shared(context: Context, config: RuntimeConfig = RuntimeConfig()): UniversalExtensionRuntime {
            sharedInstance?.let { return it }
            return create(context, config).also { sharedInstance = it }
        }

        /** Releases the process-wide instance. */
        @Synchronized
        fun releaseShared() {
            sharedInstance?.close()
            sharedInstance = null
        }
    }
}
