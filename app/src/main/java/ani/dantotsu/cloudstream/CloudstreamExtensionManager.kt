package ani.dantotsu.cloudstream

import android.content.Context
import ani.dantotsu.Mapper
import eu.kanade.tachiyomi.network.NetworkHelper
import uy.kohesive.injekt.injectLazy
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import dalvik.system.PathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Downloads, loads and unloads Cloudstream .cs3 plugins.
 *
 * The plugins are real Cloudstream plugins: their classes link against the official Cloudstream
 * library (com.lagradost.cloudstream3.*), which is on our classpath. They are loaded with a
 * PathClassLoader like the official app does, and they register their providers through the
 * official APIHolder, so both runtimes see the same objects.
 */
object CloudstreamExtensionManager {

    private val lock = Mutex()

    @Volatile
    private var appContext: Context? = null

    private val _installed = MutableStateFlow<List<CloudstreamInstalledPlugin>>(emptyList())
    val installed: StateFlow<List<CloudstreamInstalledPlugin>> = _installed

    private val _refreshTicks = MutableStateFlow(0)

    /** Bumped when the repository or plugin lists change, so open screens reload. */
    val refreshTicks: StateFlow<Int> = _refreshTicks

    fun requestRefresh() {
        _refreshTicks.value = _refreshTicks.value + 1
    }

    private val _providers = MutableStateFlow<List<MainAPI>>(emptyList())

    /** The providers of the installed plugins, ready to be used as sources. */
    val providers: StateFlow<List<MainAPI>> = _providers

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            CloudstreamNetwork.prepare()
            CloudstreamRepositoryManager.removeSeededDefaults()
            _installed.value = readInstalled()
            initialized = true
        }
        // Loading reads dex files; keep it off the main thread. The source list follows the flow.
        Thread {
            _installed.value.forEach { loadPlugin(it) }
            publishProviders()
        }.apply { name = "cloudstream-plugin-loader"; isDaemon = true }.start()
    }

    /** All plugins of the added repositories, with their repository. */
    suspend fun available(): List<CloudstreamPluginEntry> =
        CloudstreamRepositoryManager.fetchPlugins()

    suspend fun install(entry: CloudstreamPluginEntry): CloudstreamInstalledPlugin =
        withContext(Dispatchers.IO) {
            val context = appContext ?: throw IllegalStateException("Cloudstream is not initialized")
            lock.withLock {
                val directory = File(
                    CloudstreamRepositoryManager.pluginDirectory(context),
                    CloudstreamRepositoryManager.sanitize(entry.repositoryUrl),
                )
                directory.mkdirs()
                val file = File(
                    directory,
                    CloudstreamRepositoryManager.sanitize(entry.plugin.internalName) + ".cs3",
                )
                // Android 14+ refuses to load a writable dex file, so the plugin is stored
                // read-only. Make a previous copy writable again before it is overwritten.
                if (file.exists()) file.setWritable(true)
                download(entry.plugin, file)
                if (!file.setReadOnly()) {
                    throw IOException("Cannot make ${file.name} read-only")
                }

                val record = CloudstreamInstalledPlugin(
                    internalName = entry.plugin.internalName,
                    name = entry.plugin.name,
                    version = entry.plugin.version,
                    repositoryUrl = entry.repositoryUrl,
                    pluginUrl = entry.plugin.url,
                    iconUrl = entry.plugin.iconUrl,
                    language = entry.plugin.language,
                    description = entry.plugin.description,
                    filePath = file.absolutePath,
                    fileHash = entry.plugin.fileHash,
                )

                unloadPlugin(file.absolutePath)
                val loaded = loadPlugin(record)
                if (!loaded) {
                    // Never keep a plugin that the runtime cannot execute.
                    unloadPlugin(file.absolutePath)
                    file.delete()
                    throw IOException("Plugin ${record.name} did not load")
                }
                persist(_installed.value.filterNot {
                    it.internalName == record.internalName && it.repositoryUrl == record.repositoryUrl
                } + record)
                publishProviders()
                record
            }
        }

    suspend fun update(plugin: CloudstreamInstalledPlugin): CloudstreamInstalledPlugin {
        val entry = CloudstreamPluginEntry(
            plugin = CloudstreamPlugin(
                url = plugin.pluginUrl ?: throw IOException("No download link"),
                name = plugin.name,
                internalName = plugin.internalName,
                version = plugin.version,
                iconUrl = plugin.iconUrl,
                language = plugin.language,
                description = plugin.description,
                fileHash = plugin.fileHash,
            ),
            repositoryUrl = plugin.repositoryUrl,
            repositoryName = plugin.repositoryUrl,
        )
        return install(entry)
    }

    suspend fun uninstall(plugin: CloudstreamInstalledPlugin) = withContext(Dispatchers.IO) {
        lock.withLock {
            unloadPlugin(plugin.filePath)
            File(plugin.filePath).delete()
            persist(_installed.value.filterNot { it.filePath == plugin.filePath })
            publishProviders()
        }
    }

    fun removePluginsOfRepository(context: Context, repositoryUrl: String) {
        val affected = _installed.value.filter { it.repositoryUrl == repositoryUrl }
        affected.forEach { unloadPlugin(it.filePath) }
        persist(_installed.value.filterNot { it.repositoryUrl == repositoryUrl })
        publishProviders()
        File(CloudstreamRepositoryManager.pluginDirectory(context), CloudstreamRepositoryManager.sanitize(repositoryUrl))
            .deleteRecursively()
    }

    /** True when the plugin file of this entry is already installed. */
    fun isInstalled(entry: CloudstreamPluginEntry): Boolean =
        _installed.value.any {
            it.internalName == entry.plugin.internalName && it.repositoryUrl == entry.repositoryUrl
        }

    fun installedVersion(entry: CloudstreamPluginEntry): CloudstreamInstalledPlugin? =
        _installed.value.firstOrNull {
            it.internalName == entry.plugin.internalName && it.repositoryUrl == entry.repositoryUrl
        }

    private fun readInstalled(): List<CloudstreamInstalledPlugin> = runCatching {
        val raw: String = PrefManager.getVal(PrefName.CloudstreamInstalledPlugins)
        Mapper.json.decodeFromString(
            ListSerializer(CloudstreamInstalledPlugin.serializer()), raw,
        )
    }.getOrElse { emptyList() }

    private fun persist(list: List<CloudstreamInstalledPlugin>) {
        _installed.value = list
        val raw = Mapper.json.encodeToString(
            ListSerializer(CloudstreamInstalledPlugin.serializer()), list,
        )
        PrefManager.setVal(PrefName.CloudstreamInstalledPlugins, raw)
    }

    private fun publishProviders() {
        val paths = _installed.value.map { it.filePath }.toSet()
        _providers.value = APIHolder.allProviders.filter { api ->
            val pluginPath = api.sourcePlugin
            pluginPath != null && paths.contains(pluginPath)
        }
    }

    private fun loadPlugin(record: CloudstreamInstalledPlugin): Boolean {
        val context = appContext ?: return false
        val file = File(record.filePath)
        if (!file.exists()) return false
        // Plugins installed by older builds are still writable on disk; Android then refuses
        // to load their dex. Fix the permission before loading.
        if (file.canWrite() && !file.setReadOnly()) {
            Logger.log("Cloudstream: cannot make ${file.name} read-only")
            return false
        }
        return try {
            CloudstreamNetwork.prepare()
            val loader = PathClassLoader(file.absolutePath, context.classLoader)
            val manifestText = loader.getResourceAsStream("manifest.json")?.use { stream ->
                stream.reader().readText()
            } ?: throw IOException("No manifest.json in ${file.name}")
            val manifest = Mapper.json.decodeFromString(
                BasePlugin.Manifest.serializer(), manifestText,
            )
            val className = manifest.pluginClassName
                ?: throw IOException("No pluginClassName in ${file.name}")
            val pluginClass = loader.loadClass(className)
            val instance = pluginClass.getDeclaredConstructor().newInstance() as BasePlugin
            instance.filename = file.absolutePath
            // Newer plugins override load(context); older ones only load().
            if (instance is Plugin) instance.load(context) else instance.load()
            true
        } catch (t: Throwable) {
            Logger.log("Cloudstream: cannot load ${record.name}: ${t.message}")
            false
        }
    }

    private fun unloadPlugin(filePath: String) {
        val apis = APIHolder.allProviders.filter { it.sourcePlugin == filePath }
        apis.forEach { api ->
            runCatching { APIHolder.removePluginMapping(api) }
            runCatching { APIHolder.allProviders.remove(api) }
        }
    }

    private fun download(plugin: CloudstreamPlugin, destination: File) {
        val request = Request.Builder()
            .url(plugin.url)
            .header("User-Agent", "Kiroku")
            .build()
        CloudstreamNetwork.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            destination.outputStream().use { output ->
                response.body.byteStream().copyTo(output)
            }
        }
        val expected = plugin.fileHash
        if (!expected.isNullOrBlank()) {
            val actual = sha256(destination)
            if (actual != expected) {
                destination.delete()
                throw IOException("File hash mismatch for ${plugin.name}")
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return "sha256-" + digest.digest().joinToString("") { "%02x".format(it) }
    }

}
