package ani.dantotsu.runtime

import android.content.Context
import ani.dantotsu.App
import ani.dantotsu.Lazier
import ani.dantotsu.parsers.BaseParser
import ani.dantotsu.parsers.BridgeAnimeParser
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import io.chibi.bridge.models.BackendStatus
import io.chibi.bridge.models.BridgeError
import io.chibi.bridge.models.Episode
import io.chibi.bridge.models.ItemType
import io.chibi.bridge.models.Media
import io.chibi.bridge.models.Pages
import io.chibi.bridge.models.Repo
import io.chibi.bridge.models.RuntimeState
import io.chibi.bridge.models.RuntimeStatus
import io.chibi.bridge.models.Source
import io.chibi.bridge.models.Video
import io.chibi.bridge.sdk.ChibiBridgeException
import io.chibi.bridge.sdk.ChibiRuntime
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

/**
 * Host side of the ChibiExtensionRuntimeBridge.
 *
 * Aniyomi extensions are never loaded into Kiroku's process: they run inside the separately
 * installed runtime host APK ([HOST_PACKAGE]) and this object only talks to it through the bridge
 * SDK. It owns the single [ChibiRuntime] instance for the process, mirrors its state into flows the
 * UI can observe, and exposes the runtime's sources as Kiroku parsers.
 *
 * Runtime failures are reported through [message] instead of being thrown into the UI; the parser
 * calls return empty lists on failure because [BaseParser] has no error channel.
 */
object ExtensionRuntime {

    /** Runtime backend that executes Aniyomi extensions. */
    const val BACKEND_ID = "aniyomi"

    /** Package of the runtime host APK that executes the extensions. */
    const val HOST_PACKAGE = "io.chibi.runtimehost"

    /** Where a user without the runtime host can download it. */
    const val RUNTIME_RELEASES_URL =
        "https://github.com/saizenasato/ChibiExtensionRuntimeBridge/releases/latest"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    @Volatile
    private var runtimeInstance: ChibiRuntime? = null

    private val _status = MutableStateFlow(RuntimeStatus())
    val status: StateFlow<RuntimeStatus> = _status.asStateFlow()

    /** Status of the Aniyomi backend as reported by the runtime host. */
    private val _backend = MutableStateFlow<BackendStatus?>(null)
    val backend: StateFlow<BackendStatus?> = _backend.asStateFlow()

    /** Sources installed in the runtime, one parser each. */
    private val _sources = MutableStateFlow<List<Source>>(emptyList())
    val sources: StateFlow<List<Source>> = _sources.asStateFlow()

    private val _repositories = MutableStateFlow<List<Repo>>(emptyList())
    val repositories: StateFlow<List<Repo>> = _repositories.asStateFlow()

    /** Every source the configured repositories offer. */
    private val _available = MutableStateFlow<List<Source>>(emptyList())
    val available: StateFlow<List<Source>> = _available.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Invoked when the installed runtime sources change; rebuilds the source list. */
    var onExtensionsChanged: (() -> Unit)? = null

    val isEnabled: Boolean
        get() = runCatching { PrefManager.getVal<Boolean>(PrefName.ExtensionRuntimeEnabled) }
            .getOrDefault(false)

    fun setEnabled(enabled: Boolean) {
        PrefManager.setVal(PrefName.ExtensionRuntimeEnabled, enabled)
        onExtensionsChanged?.invoke()
        if (enabled) scope.launch { connect() }
    }

    /** True when the runtime host APK is installed on the device. */
    fun isHostInstalled(): Boolean = runtime()?.installedHosts()?.isNotEmpty() == true

    fun clearMessage() {
        _message.value = null
    }

    private fun context(): Context? = App.instance ?: App.context

    private fun runtime(): ChibiRuntime? {
        runtimeInstance?.let { return it }
        val context = context() ?: return null
        return synchronized(this) {
            runtimeInstance ?: ChibiRuntime(context).also { created -> runtimeInstance = created }
        }
    }

    suspend fun connect(): RuntimeStatus {
        val runtime = runtime() ?: return failedStatus("The application context is not available")
        return ensureConnected(runtime)
    }

    private suspend fun ensureConnected(runtime: ChibiRuntime): RuntimeStatus =
        connectMutex.withLock {
            _busy.value = true
            try {
                runtime.connect()
                runtime.initialize()
                val status = runtime.status()
                _status.value = status
                refreshInstalled(runtime)
                // The runtime fills its source list while this coroutine runs, which can be
                // after AnimeSources built its initial list; rebuild it now that we have it.
                onExtensionsChanged?.invoke()
                status
            } catch (e: CancellationException) {
                throw e
            } catch (e: ChibiBridgeException) {
                val failed = RuntimeStatus(state = stateFor(e.error), error = e.error)
                _status.value = failed
                failed
            } catch (t: Throwable) {
                failedStatus(t.message ?: t.javaClass.simpleName).also { _status.value = it }
            } finally {
                _busy.value = false
            }
        }

    private fun stateFor(error: BridgeError): RuntimeState = when (error.code) {
        BridgeError.CODE_HOST_NOT_INSTALLED -> RuntimeState.NOT_INSTALLED
        BridgeError.CODE_HOST_NOT_READY -> RuntimeState.LOADING
        else -> RuntimeState.ERROR
    }

    private fun failedStatus(message: String, error: BridgeError? = null): RuntimeStatus {
        val failure = error ?: BridgeError(BridgeError.CODE_HOST_NOT_READY, message)
        return RuntimeStatus(
            state = stateFor(failure),
            error = failure,
        ).also { Logger.log("Runtime: $message") }
    }

    private suspend fun refreshInstalled(runtime: ChibiRuntime) {
        runCatching {
            _sources.value = runtime.installedSources(BACKEND_ID, ItemType.ANIME)
                .sortedBy { it.name.lowercase() }
        }.onFailure { Logger.log("Runtime: could not list sources: ${it.message}") }

        runCatching {
            _repositories.value = runtime.repositories(BACKEND_ID, ItemType.ANIME)
                .sortedBy { (it.name ?: it.url).lowercase() }
        }.onFailure { Logger.log("Runtime: could not list repositories: ${it.message}") }

        runCatching { _backend.value = runtime.backendStatus(BACKEND_ID) }
            .onFailure { Logger.log("Runtime: could not read the backend status: ${it.message}") }
    }

    /** Re-reads the installed sources and repositories. */
    suspend fun refresh() {
        val runtime = runtime() ?: return
        ensureConnected(runtime)
        refreshInstalled(runtime)
        onExtensionsChanged?.invoke()
    }

    /** Lists every source offered by the configured repositories. */
    suspend fun loadCatalog() {
        mutate("Could not load the repository catalogue") { runtime ->
            _available.value = runtime.availableSources(BACKEND_ID, ItemType.ANIME)
                .sortedBy { it.name.lowercase() }
        }
    }

    suspend fun installSource(source: Source) =
        mutate("Could not install ${source.name}") { it.install(BACKEND_ID, source) }

    suspend fun updateSource(source: Source) =
        mutate("Could not update ${source.name}") { it.update(BACKEND_ID, source) }

    suspend fun uninstallSource(source: Source) =
        mutate("Could not remove ${source.name}") { it.uninstall(BACKEND_ID, source) }

    /** Asks the runtime to rescan the installed extension packages. */
    suspend fun reloadSources() =
        mutate("Could not reload the extensions") { it.refresh(BACKEND_ID) }

    suspend fun addRepository(url: String) =
        mutate("Could not add the repository") {
            it.addRepository(BACKEND_ID, url, ItemType.ANIME)
        }

    suspend fun removeRepository(url: String) =
        mutate("Could not remove the repository") {
            it.removeRepository(BACKEND_ID, url, ItemType.ANIME)
        }

    private suspend fun mutate(
        failure: String,
        block: suspend (ChibiRuntime) -> Unit,
    ) {
        val runtime = runtime() ?: return
        _busy.value = true
        try {
            ensureConnected(runtime)
            block(runtime)
            refreshInstalled(runtime)
            onExtensionsChanged?.invoke()
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChibiBridgeException) {
            reportFailure("$failure [${e.error.code}]", e)
        } catch (t: Throwable) {
            reportFailure(failure, t)
        } finally {
            _busy.value = false
        }
    }

    private fun reportFailure(prefix: String, throwable: Throwable) {
        val detail = throwable.message ?: throwable.javaClass.simpleName
        _message.value = "$prefix: $detail"
        Logger.log("Runtime: $prefix: $detail")
    }

    // ---------------------------------------------------------------- sources

    suspend fun search(sourceId: String, query: String, page: Int = 1): Pages =
        requireRuntime().search(BACKEND_ID, sourceId, query, page)

    suspend fun detail(sourceId: String, media: Media): Media =
        requireRuntime().detail(BACKEND_ID, sourceId, media)

    suspend fun videos(sourceId: String, episode: Episode): List<Video> =
        requireRuntime().videoList(BACKEND_ID, sourceId, episode)

    private suspend fun requireRuntime(): ChibiRuntime {
        val runtime = runtime()
            ?: throw ChibiBridgeException(
                BridgeError.CODE_HOST_NOT_INSTALLED,
                "The application context is not available",
            )
        val status = ensureConnected(runtime)
        if (status.state != RuntimeState.READY) {
            throw ChibiBridgeException(
                status.error ?: BridgeError(
                    BridgeError.CODE_HOST_NOT_READY,
                    "The extension runtime is not available.",
                )
            )
        }
        return runtime
    }

    /**
     * One parser per source installed in the runtime. Extensions always expose at least their own
     * source, so [sources] is the complete list.
     */
    fun parsers(): List<Lazier<BaseParser>> {
        if (!isEnabled) return emptyList()
        return _sources.value.map { source ->
            Lazier<BaseParser>(
                { BridgeAnimeParser(source) },
                source.name,
            )
        }
    }
}
