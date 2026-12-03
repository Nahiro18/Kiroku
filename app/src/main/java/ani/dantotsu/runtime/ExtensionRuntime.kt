package ani.dantotsu.runtime

import android.content.Context
import android.net.Uri
import ani.dantotsu.App
import ani.dantotsu.Lazier
import ani.dantotsu.parsers.BaseParser
import ani.dantotsu.parsers.BridgeAnimeParser
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import com.universalruntime.adapter.ArtifactPolicy
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.Episode
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.ExtensionKind
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PageSource
import com.universalruntime.core.model.PagedResult
import com.universalruntime.core.model.RuntimeInfo
import com.universalruntime.core.model.VideoSource
import com.universalruntime.sdk.RuntimeConfig
import com.universalruntime.sdk.RuntimeState
import com.universalruntime.sdk.UniversalExtensionRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Host side of the AnymeX extension runtime.
 *
 * There is no separate runtime app any more: [UniversalExtensionRuntime] loads the *unmodified*
 * `anymex_runtime_host.apk` published by
 * [AnymeXExtensionRuntimeBridge](https://github.com/RyanYuuki/AnymeXExtensionRuntimeBridge) into this
 * process — the same artifact and the same class-loader rules AnymeX's Flutter plugin uses. Extension
 * code, extractors and their network stack therefore run inside that runtime, not in Kiroku, and
 * Kiroku only translates between the runtime's models and its own parsers.
 *
 * This object owns the single runtime instance for the process, mirrors its lifecycle into [state]
 * for the UI, and exposes the installed sources as Kiroku parsers.
 *
 * Runtime failures are reported through [message] instead of being thrown into the UI; parser calls
 * return empty lists on failure because [BaseParser] has no error channel.
 */
object ExtensionRuntime {

    /** Upstream runtime that executes Aniyomi extensions; the source of truth for this integration. */
    const val UPSTREAM_REPOSITORY = "https://github.com/RyanYuuki/AnymeXExtensionRuntimeBridge"

    /** Where the runtime and its releases can be inspected/downloaded. */
    const val RUNTIME_RELEASES_URL = "$UPSTREAM_REPOSITORY/releases/latest"

    /** Kotlin SDK that loads the upstream runtime in-process; the native counterpart of AnymeX's plugin. */
    const val KOTLIN_SDK_REPOSITORY = "https://github.com/saizenasato/universal-anymex-kotlin"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    @Volatile
    private var runtimeInstance: UniversalExtensionRuntime? = null

    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.Disconnected)

    /** Connection lifecycle: disconnected, preparing/downloading, loading the host, ready, failed. */
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    /** Sources the runtime reports as installed, sorted by name. */
    private val _sources = MutableStateFlow<List<ExtensionInfo>>(emptyList())
    val sources: StateFlow<List<ExtensionInfo>> = _sources.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Invoked when the installed runtime sources change; rebuilds the source list. */
    var onExtensionsChanged: (() -> Unit)? = null

    /**
     * The "Tachiyomi / Aniyomi Engine" switch is the single source of truth for *how* anime
     * extensions are installed (runtime vs. the phone's package installer). It deliberately does
     * not gate anything that is already installed: switching it off must never hide an installed
     * extension from the sources or the picker, and [PrefName.ExtensionRuntimeEnabled] follows it
     * rather than drifting apart from it.
     */
    val isEnabled: Boolean
        get() = runCatching { PrefManager.getVal<Boolean>(PrefName.EngineTachiyomi) }
            .getOrDefault(true)

    fun setEnabled(enabled: Boolean) {
        PrefManager.setVal(PrefName.EngineTachiyomi, enabled)
        PrefManager.setVal(PrefName.ExtensionRuntimeEnabled, enabled)
        onExtensionsChanged?.invoke()
        if (enabled) scope.launch { connect() }
    }

    /** Details of the loaded runtime, or `null` while it is not ready. */
    fun info(): RuntimeInfo? = (_state.value as? RuntimeState.Ready)?.info

    /** True once the upstream runtime is loaded and can execute extensions. */
    fun isReady(): Boolean = _state.value is RuntimeState.Ready

    fun clearMessage() {
        _message.value = null
    }

    private fun context(): Context? = App.instance ?: App.context

    private fun runtime(): UniversalExtensionRuntime? {
        runtimeInstance?.let { return it }
        val context = context() ?: return null
        return synchronized(this) {
            runtimeInstance ?: createRuntime(context).also { created ->
                runtimeInstance = created
                scope.launch { created.state.collect { _state.value = it } }
            }
        }
    }

    private fun createRuntime(context: Context): UniversalExtensionRuntime =
        UniversalExtensionRuntime.create(
            context.applicationContext,
            RuntimeConfig(
                // The runtime APK is downloaded once from the pinned upstream release, verified
                // against its SHA-256 and cached in app storage: Kiroku never bundles or forks it.
                artifactPolicy = ArtifactPolicy.PINNED_DOWNLOAD,
                logger = { line ->
                    if (line.level.equals("ERROR", ignoreCase = true) ||
                        line.level.equals("WARN", ignoreCase = true)
                    ) {
                        Logger.log("Runtime ${line.tag}: ${line.message}")
                    }
                },
            ),
        )

    /** Loads the runtime if needed, then re-reads the installed sources. */
    suspend fun connect(): RuntimeState = connectMutex.withLock {
        val runtime = runtime() ?: return@withLock fail("The application context is not available")
        _busy.value = true
        try {
            withContext(Dispatchers.IO) {
                if (!isReady()) runtime.connect()
            }
            refreshInstalled(runtime)
            // The runtime fills its source list while this coroutine runs, which can be after
            // AnimeSources built its initial list; rebuild it now that we have the sources.
            onExtensionsChanged?.invoke()
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (f: RuntimeFailure) {
            fail(f.message ?: f.javaClass.simpleName)
        } catch (t: Throwable) {
            fail(t.message ?: t.javaClass.simpleName)
        } finally {
            _busy.value = false
        }
        _state.value
    }

    private fun fail(reason: String): RuntimeState {
        _message.value = reason
        Logger.log("Runtime: $reason")
        return _state.value
    }

    private suspend fun refreshInstalled(runtime: UniversalExtensionRuntime) {
        runCatching {
            _sources.value = runtime.extensions.installed(ExtensionKind.ANIME)
                .sortedBy { it.name.lowercase() }
        }.onFailure { Logger.log("Runtime: could not list sources: ${it.message}") }
    }

    /** Re-reads the installed sources (after installing/removing extensions). */
    suspend fun refresh() {
        val runtime = runtime() ?: return
        _busy.value = true
        try {
            if (!isReady()) {
                connect()
                return
            }
            refreshInstalled(runtime)
            onExtensionsChanged?.invoke()
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            report("Could not reload the extensions", t)
        } finally {
            _busy.value = false
        }
    }

    /**
     * Installs an extension APK. The file is copied into the folder the upstream loader scans and
     * the runtime re-runs its own discovery; Kiroku does not parse or load the extension itself.
     */
    suspend fun install(uri: Uri) = mutate("Could not install the extension") { runtime ->
        val context = context() ?: error("The application context is not available")
        val cacheFile = File(context.cacheDir, "runtime-extension.apk")
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { input ->
                cacheFile.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Could not read the selected file")
        }
        try {
            runtime.extensions.install(cacheFile, ExtensionKind.ANIME)
        } finally {
            cacheFile.delete()
        }
    }

    /** Installs an already downloaded extension APK (e.g. from a repository index). */
    suspend fun install(apkFile: File) = mutate("Could not install the extension") { runtime ->
        runtime.extensions.install(apkFile, ExtensionKind.ANIME)
    }

    /** Removes an installed extension package from the runtime's extension folder. */
    suspend fun uninstall(source: ExtensionInfo) =
        mutate("Could not remove ${source.name}") { runtime ->
            val packageName = source.packageName
                ?: throw RuntimeFailure.InvalidArgument("${source.name} has no package name")
            runtime.extensions.uninstall(packageName)
        }

    private suspend fun mutate(
        failure: String,
        block: suspend (UniversalExtensionRuntime) -> Unit,
    ) {
        val runtime = runtime() ?: return
        _busy.value = true
        try {
            if (!isReady()) {
                connect()
                if (!isReady()) return
            }
            block(runtime)
            refreshInstalled(runtime)
            onExtensionsChanged?.invoke()
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            report(failure, t)
        } finally {
            _busy.value = false
        }
    }

    private fun report(prefix: String, throwable: Throwable) {
        val detail = throwable.message ?: throwable.javaClass.simpleName
        _message.value = "$prefix: $detail"
        Logger.log("Runtime: $prefix: $detail")
    }

    // ---------------------------------------------------------------- sources

    suspend fun search(source: ExtensionInfo, query: String, page: Int = 1): PagedResult<MediaItem> {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) { runtime.anime.search(source, query, page) }
    }

    suspend fun detail(source: ExtensionInfo, media: MediaItem): MediaDetails {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) { runtime.anime.details(source, media) }
    }

    suspend fun videos(source: ExtensionInfo, episode: Episode): List<VideoSource> {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) { runtime.anime.videoList(source, episode) }
    }

    // ---------------------------------------------------------------- kotatsu (manga)

    /** Folder scanned by the runtime's Kotatsu loader for parser jars. */
    val kotatsuExtensionsDir: File
        get() = File(context()?.filesDir ?: error("The application context is not available"), "kotatsu")

    /** Kotatsu manga parsers installed on disk, as the runtime reports them. */
    suspend fun kotatsuExtensions(): List<ExtensionInfo> {
        val runtime = requireRuntime()
        val dir = kotatsuExtensionsDir.apply { mkdirs() }
        return withContext(Dispatchers.IO) { runtime.kotatsu.loadExtensions(dir.absolutePath) }
    }

    suspend fun kotatsuSearch(
        source: ExtensionInfo,
        query: String,
        page: Int = 1,
    ): PagedResult<MediaItem> {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) { runtime.kotatsu.search(source.sourceId, query, page) }
    }

    suspend fun kotatsuDetail(source: ExtensionInfo, media: MediaItem): MediaDetails {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) { runtime.kotatsu.details(source.sourceId, media) }
    }

    suspend fun kotatsuPages(
        source: ExtensionInfo,
        chapterUrl: String,
        chapterName: String,
    ): List<PageSource> {
        val runtime = requireRuntime()
        return withContext(Dispatchers.IO) {
            runtime.kotatsu.pageList(source.sourceId, chapterUrl, chapterName)
        }
    }

    private suspend fun requireRuntime(): UniversalExtensionRuntime {
        val runtime = runtime() ?: throw RuntimeFailure.HostLoadFailed(
            "The application context is not available",
        )
        if (!isReady()) connect()
        if (!isReady()) {
            throw RuntimeFailure.NotConnected()
        }
        return runtime
    }

    /** One parser per source installed in the runtime. */
    fun parsers(): List<Lazier<BaseParser>> =
        _sources.value.map { source ->
            Lazier<BaseParser>(
                { BridgeAnimeParser(source) },
                source.name,
            )
        }
}
