package ani.dantotsu.runtime

import android.content.Context
import ani.dantotsu.App
import ani.dantotsu.Lazier
import ani.dantotsu.parsers.BaseParser
import ani.dantotsu.parsers.BridgeAnimeParser
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import io.kiroku.runtime.bridge.BridgeConfig
import io.kiroku.runtime.bridge.api.BridgeEvent
import io.kiroku.runtime.bridge.client.KirokuRuntimeBridge
import io.kiroku.runtime.bridge.connection.RuntimeAvailability
import io.kiroku.runtime.bridge.errors.ExtensionBridgeException
import io.kiroku.runtime.ipc.Anime
import io.kiroku.runtime.ipc.BackendType
import io.kiroku.runtime.ipc.ErrorCode
import io.kiroku.runtime.ipc.Extension
import io.kiroku.runtime.ipc.ExtensionRepository
import io.kiroku.runtime.ipc.ExtensionSourceInfo
import io.kiroku.runtime.ipc.RepositoryExtension
import io.kiroku.runtime.ipc.RuntimeState
import io.kiroku.runtime.ipc.RuntimeStatus
import io.kiroku.runtime.ipc.StreamSource
import io.kiroku.runtime.ipc.Episode as RuntimeEpisode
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
 * Host side of the KirokuExtensionRuntimeBridge.
 *
 * Extensions are executed by a separate app ([RUNTIME_PACKAGE]), never in Kiroku's own process.
 * This object owns the single [KirokuRuntimeBridge] instance for the process, mirrors its state
 * into flows the UI can observe, and exposes the extension sources as Kiroku parsers.
 *
 * Every operation reports failures to [message] instead of throwing into the UI; the parser calls
 * still return empty lists on failure because [BaseParser] has no error channel.
 */
object ExtensionRuntime {

    /** Package of the Runtime Host APK that executes Aniyomi and CloudStream extensions. */
    const val RUNTIME_PACKAGE = "io.kiroku.runtime.host"

    /** Where a user without the runtime can download it. */
    const val RUNTIME_RELEASES_URL =
        "https://github.com/rho0908A/KirokuExtensionRuntimeBridge/releases/latest"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()

    @Volatile
    private var bridgeInstance: KirokuRuntimeBridge? = null

    private val _status = MutableStateFlow(RuntimeStatus(state = RuntimeState.IDLE))
    val status: StateFlow<RuntimeStatus> = _status.asStateFlow()

    /** Extensions installed in the runtime, with their sources. */
    private val _extensions = MutableStateFlow<List<Extension>>(emptyList())
    val extensions: StateFlow<List<Extension>> = _extensions.asStateFlow()

    private val _repositories = MutableStateFlow<List<ExtensionRepository>>(emptyList())
    val repositories: StateFlow<List<ExtensionRepository>> = _repositories.asStateFlow()

    /** Every extension advertised by the enabled repositories. */
    private val _available = MutableStateFlow<List<RepositoryExtension>>(emptyList())
    val available: StateFlow<List<RepositoryExtension>> = _available.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Invoked when the runtime's extension list changes; rebuilds the source list. */
    var onExtensionsChanged: (() -> Unit)? = null

    val isEnabled: Boolean
        get() = runCatching { PrefManager.getVal<Boolean>(PrefName.ExtensionRuntimeEnabled) }
            .getOrDefault(false)

    fun setEnabled(enabled: Boolean) {
        PrefManager.setVal(PrefName.ExtensionRuntimeEnabled, enabled)
        onExtensionsChanged?.invoke()
        if (enabled) scope.launch { connect() }
    }

    fun availability(): RuntimeAvailability =
        context()?.let { RuntimeAvailability.check(it) }
            ?: RuntimeAvailability.Unknown("The application context is not available")

    fun clearMessage() {
        _message.value = null
    }

    private fun context(): Context? = App.instance ?: App.context

    private fun bridge(): KirokuRuntimeBridge? {
        bridgeInstance?.let { return it }
        val context = context() ?: return null
        return synchronized(this) {
            bridgeInstance ?: KirokuRuntimeBridge(
                context,
                BridgeConfig(logTag = "KirokuRuntime"),
            ).also { created ->
                bridgeInstance = created
                scope.launch {
                    created.status.collect { status ->
                        _status.value = status
                        if (status.isConnected) refreshInstalled(created)
                    }
                }
                scope.launch {
                    created.events.collect { event -> handleEvent(event) }
                }
            }
        }
    }

    private suspend fun handleEvent(event: BridgeEvent) {
        when (event) {
            is BridgeEvent.Installed,
            is BridgeEvent.Uninstalled,
            is BridgeEvent.ExtensionLoaded,
            is BridgeEvent.ExtensionFailed -> {
                bridgeInstance?.let { refreshInstalled(it) }
                onExtensionsChanged?.invoke()
            }

            is BridgeEvent.InstallProgress -> {
                _message.value = if (event.totalBytes > 0) {
                    "Installing ${event.extensionId}: ${event.bytesDownloaded * 100 / event.totalBytes}%"
                } else {
                    "Installing ${event.extensionId}: ${event.phase}"
                }
            }

            is BridgeEvent.RuntimeError -> {
                _message.value = event.message
                Logger.log("Runtime error (${event.code}): ${event.message}")
            }

            is BridgeEvent.Log -> Logger.log("Runtime: ${event.entry.message}")

            is BridgeEvent.StateChanged -> Unit
        }
    }

    suspend fun connect(): RuntimeStatus {
        val bridge = bridge() ?: return RuntimeStatus(
            state = RuntimeState.FAILED,
            message = "The application context is not available",
        )
        return ensureConnected(bridge)
    }

    private suspend fun ensureConnected(bridge: KirokuRuntimeBridge): RuntimeStatus =
        connectMutex.withLock {
            bridge.currentStatus().takeIf { it.isConnected }?.let { return@withLock it }

            _busy.value = true
            try {
                val status = runCatching { bridge.connect() }
                    .getOrElse { throwable ->
                        RuntimeStatus(
                            state = RuntimeState.FAILED,
                            message = throwable.message ?: throwable.javaClass.simpleName,
                        )
                    }
                _status.value = status
                if (status.isConnected) refreshInstalled(bridge)
                status
            } catch (e: ExtensionBridgeException) {
                val failed = RuntimeStatus(
                    state = RuntimeState.FAILED,
                    message = e.message,
                    error = e.toError(),
                )
                _status.value = failed
                failed
            } finally {
                _busy.value = false
            }
        }

    private suspend fun refreshInstalled(bridge: KirokuRuntimeBridge) {
        runCatching {
            _extensions.value = bridge.getExtensions()
                .filter { it.isInstalled }
                .sortedBy { it.metadata.name.lowercase() }
        }.onFailure { Logger.log("Runtime: could not list extensions: ${it.message}") }

        runCatching { _repositories.value = bridge.getRepositories() }
            .onFailure { Logger.log("Runtime: could not list repositories: ${it.message}") }
    }

    /** Re-reads the installed extensions and repositories. */
    suspend fun refresh() {
        val bridge = bridge() ?: return
        ensureConnected(bridge)
        refreshInstalled(bridge)
        onExtensionsChanged?.invoke()
    }

    /** Downloads every enabled repository index and lists the extensions they offer. */
    suspend fun loadCatalog() {
        val bridge = bridge() ?: return
        ensureConnected(bridge)
        _busy.value = true
        try {
            _available.value = bridge.getAvailableExtensions()
                .sortedBy { it.name.lowercase() }
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("Could not load the repository catalogue", e)
        } finally {
            _busy.value = false
        }
    }

    suspend fun installExtension(id: String) =
        mutate("Could not install $id") { it.installExtension(id) }

    suspend fun updateExtension(id: String) =
        mutate("Could not update $id") { it.updateExtension(id) }

    suspend fun uninstallExtension(id: String) =
        mutate("Could not remove $id") { it.uninstallExtension(id) }

    suspend fun reloadExtensions() =
        mutate("Could not reload the extensions") { it.reloadExtensions() }

    suspend fun addRepository(url: String, backend: BackendType) =
        mutate("Could not add the repository") { it.addRepository(url, backend) }

    suspend fun removeRepository(repositoryId: String) =
        mutate("Could not remove the repository") { it.removeRepository(repositoryId) }

    private suspend fun mutate(
        failure: String,
        block: suspend (KirokuRuntimeBridge) -> Unit,
    ) {
        _busy.value = true
        try {
            val bridge = activeBridge()
            block(bridge)
            refreshInstalled(bridge)
            onExtensionsChanged?.invoke()
            clearMessage()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure(failure, e)
        } finally {
            _busy.value = false
        }
    }

    private fun reportFailure(prefix: String, throwable: Throwable) {
        val detail = throwable.message ?: throwable.javaClass.simpleName
        _message.value = "$prefix: $detail"
        Logger.log("Runtime: $prefix: $detail")
    }

    private suspend fun activeBridge(): KirokuRuntimeBridge {
        val bridge = bridge() ?: throw ExtensionBridgeException.notConnected()
        val status = ensureConnected(bridge)
        if (!status.isConnected) {
            throw ExtensionBridgeException(
                code = status.error?.code ?: ErrorCode.NOT_CONNECTED,
                message = status.message ?: "The extension runtime is not available.",
                retryable = true,
            )
        }
        return bridge
    }

    suspend fun search(extensionId: String, query: String, sourceId: String?): List<Anime> =
        activeBridge().search(extensionId, query, sourceId)

    suspend fun episodes(
        extensionId: String,
        animeId: String,
        sourceId: String?,
    ): List<RuntimeEpisode> = activeBridge().getEpisodes(extensionId, animeId, sourceId)

    suspend fun extractStreams(
        extensionId: String,
        episodeId: String,
        sourceId: String?,
    ): List<StreamSource> = activeBridge().extractStreams(extensionId, episodeId, sourceId)

    /**
     * One parser per source of every installed, loadable extension. Extensions without an
     * explicit source list are exposed as a single parser named after the extension.
     */
    fun parsers(): List<Lazier<BaseParser>> {
        if (!isEnabled) return emptyList()
        return _extensions.value
            .filter { it.isInstalled && it.loadError == null }
            .flatMap { extension ->
                val sources = extension.sources.ifEmpty {
                    listOf(ExtensionSourceInfo(id = "", name = extension.metadata.name))
                }
                sources.map { source ->
                    Lazier<BaseParser>(
                        { BridgeAnimeParser(extension, source) },
                        source.name.ifBlank { extension.metadata.name },
                    )
                }
            }
    }
}
