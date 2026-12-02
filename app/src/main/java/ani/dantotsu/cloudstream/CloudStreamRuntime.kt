package ani.dantotsu.cloudstream

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Build
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import ani.dantotsu.util.Logger
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import dalvik.system.PathClassLoader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer

data class CloudStreamProvider(
    val api: MainAPI,
    val extension: CloudStreamInstalled,
) {
    val name: String get() = api.name
    val language: String get() = api.lang
    val mainUrl: String get() = api.mainUrl
}

/**
 * Loads CloudStream `.cs3` plugins and registers their [MainAPI] providers.
 *
 * The plugin archive contains a `classes.dex` compiled against the real CloudStream
 * library (`com.lagradost.cloudstream3`). That library is a dependency of Kiroku, so a
 * [PathClassLoader] whose parent is the app class loader can resolve the superclass and
 * all API models. `manifest.json` inside the archive names the [BasePlugin] subclass.
 */
object CloudStreamRuntime {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    private val _providers = MutableStateFlow<List<CloudStreamProvider>>(emptyList())
    val providers = _providers.asStateFlow()

    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors = _errors.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    var onProvidersChanged: (() -> Unit)? = null

    val isLoaded: Boolean get() = loaded

    suspend fun ensureLoaded() {
        if (loaded) return
        reload()
    }

    suspend fun reload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val context: Context = try {
                CloudStreamExtensionManager.context
            } catch (e: Exception) {
                Logger.log("CloudStream: runtime has no context: ${e.message}")
                return@withLock
            }
            CloudStreamApp.context = context
            // A dex copy left behind by an earlier build can be in a state ART refuses to load,
            // so the extracted copies are always rebuilt from the archives on reload.
            runCatching {
                File(context.codeCacheDir, "cloudstream-dex").listFiles()?.forEach { it.delete() }
            }
            val installed = CloudStreamExtensionManager.installed.value
            APIHolder.allProviders.clear()
            val providers = mutableListOf<CloudStreamProvider>()
            val errors = mutableMapOf<String, String>()

            for (plugin in installed) {
                try {
                    loadPlugin(context, plugin, providers)
                } catch (t: Throwable) {
                    val message = t.message?.takeIf { it.isNotBlank() }
                        ?: t::class.java.simpleName
                    errors[plugin.internalName] = message
                    Logger.log("CloudStream: failed to load ${plugin.displayName}: $message")
                    Logger.log(t)
                }
            }

            _providers.value = providers
            _errors.value = errors
            loaded = true
            Logger.log(
                "CloudStream: ${providers.size} providers loaded from ${installed.size} plugins"
            )
            onProvidersChanged?.invoke()
        }
    }

    private fun loadPlugin(
        context: Context,
        installed: CloudStreamInstalled,
        out: MutableList<CloudStreamProvider>,
    ) {
        val file = File(CloudStreamExtensionManager.pluginsDir, installed.fileName)
        if (!file.isFile) {
            throw IllegalStateException("Plugin file is missing")
        }
        val manifest = readManifest(file)
            ?: throw IllegalStateException("Plugin has no valid manifest.json")

        val className = manifest.pluginClassName
            ?: throw IllegalStateException("Plugin manifest has no pluginClassName")

        val before: Set<MainAPI> = APIHolder.allProviders.toSet()
        var pluginClass: Class<*>? = null
        var lastError: Throwable? = null
        for (loader in createClassLoaders(context, file)) {
            try {
                pluginClass = loader.loadClass(className)
                break
            } catch (t: Throwable) {
                lastError = t
                Logger.log(
                    "CloudStream: ${file.name} could not load $className with " +
                        "${loader.javaClass.simpleName}: ${t.message}"
                )
            }
        }
        val resolved = pluginClass ?: throw IllegalStateException(
            lastError?.message ?: "$className could not be loaded from ${file.name}"
        )
        val created = runCatching {
            resolved.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        }.getOrElse {
            // A plugin compiled as a Kotlin `object` has no public constructor; use its instance.
            resolved.getField("INSTANCE").get(null)
        }
        val instance = created as? BasePlugin
            ?: throw IllegalStateException("$className does not extend BasePlugin")
        instance.filename = file.absolutePath
        val plugin = instance as? Plugin
        // Plugins that ship strings/layouts read them from `Plugin.resources`; CloudStream fills
        // it from the archive before `load()` and without it those plugins crash while loading
        // and register no provider at all.
        if (plugin != null && manifest.requiresResources) {
            runCatching { plugin.resources = archiveResources(context, file) }
                .onFailure {
                    Logger.log(
                        "CloudStream: could not attach resources to ${installed.displayName}: " +
                            "${it.message}"
                    )
                }
        }
        // CloudStream loads a `Plugin` through `load(context)` and only falls back to the
        // no-argument `load()` for older plugins that extend `BasePlugin` directly. Extensions
        // written for current CloudStream register their providers in `load(context)`, so calling
        // `load()` for every plugin silently left those plugins without any provider.
        //
        // A plugin can register its providers and *then* throw (a failing extractor registration,
        // an optional settings hook). Those providers are already valid, so the failure is kept
        // aside and only reported when the plugin produced nothing at all.
        var loadError: Throwable? = null
        try {
            if (plugin != null) plugin.load(context) else instance.load()
        } catch (t: Throwable) {
            loadError = t
        }

        val added = (APIHolder.allProviders.toSet() - before).toMutableSet()

        if (added.isEmpty()) {
            // Some plugins register through APIHolder directly without the BasePlugin helper.
            val registered = APIHolder.allProviders.filter {
                it.sourcePlugin == file.absolutePath
            }
            added.addAll(registered)
        }

        val usable = added.filter { it.name.isNotBlank() && it.name != "NONE" }
        usable.forEach { api -> out.add(CloudStreamProvider(api, installed)) }

        if (usable.isEmpty()) {
            throw loadError ?: IllegalStateException("${installed.displayName} registered no provider")
        }
        if (loadError != null) {
            Logger.log(
                "CloudStream: ${installed.displayName} registered ${usable.size} provider(s) but " +
                    "load reported ${loadError.message ?: loadError.javaClass.simpleName}"
            )
        }
    }

    /**
     * Resources of the plugin archive, attached the same way CloudStream does it: an
     * [AssetManager] that also knows the archive path, wrapped in a [Resources] for the plugin.
     */
    @Suppress("DEPRECATION")
    private fun archiveResources(context: Context, file: File): Resources {
        val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
        AssetManager::class.java.getMethod("addAssetPath", String::class.java)
            .invoke(assets, file.absolutePath)
        return Resources(assets, context.resources.displayMetrics, context.resources.configuration)
    }

    /** Reads `manifest.json` straight from the plugin archive; no class loader is involved. */
    private fun readManifest(file: File): CloudStreamPluginManifest? =
        runCatching {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("manifest.json") ?: return@use null
                val text = zip.getInputStream(entry).use { stream ->
                    stream.readBytes().toString(Charsets.UTF_8)
                }
                json.decodeFromString<CloudStreamPluginManifest>(text)
            }
        }.getOrNull()

    /**
     * Three ways of loading the plugin code, tried in order.
     *
     * First every dex byte of the archive, straight into memory: nothing is written to disk, so
     * file permissions and stale cache entries cannot break loading. Then the archive itself,
     * exactly like CloudStream does, and finally a re-packed jar holding every dex the archive
     * ships (`classes.dex`, `classes2.dex`, ...) for older devices and multi-dex plugins.
     *
     * Android 14+ only accepts a code path the app cannot write to, so both the archive and the
     * re-packed jar are marked read-only before they are handed to ART.
     */
    private fun createClassLoaders(context: Context, file: File): List<ClassLoader> {
        val loaders = mutableListOf<ClassLoader>()
        // In-memory loading comes first: ART reads the dex bytes straight from the archive, so a
        // file permission or a stale cache can never stop the plugin from loading. This is also
        // what makes plugins work on Android 14+, which refuses to load a writable dex file.
        runCatching { inMemoryLoader(context, file) }
            .onSuccess { loaders += it }
            .onFailure {
                Logger.log("CloudStream: in-memory loader failed for ${file.name}: ${it.message}")
            }
        runCatching { if (file.canWrite()) file.setReadOnly() }
            .onFailure { Logger.log("CloudStream: could not make ${file.name} read-only: ${it.message}") }
        runCatching { PathClassLoader(file.absolutePath, context.classLoader) }
            .onSuccess { loaders += it }
            .onFailure {
                Logger.log("CloudStream: archive loader failed for ${file.name}: ${it.message}")
            }
        runCatching { repackedDexLoader(context, file) }
            .onSuccess { loaders += it }
            .onFailure {
                Logger.log("CloudStream: extracted dex loader failed for ${file.name}: ${it.message}")
            }
        if (loaders.isEmpty()) {
            throw IllegalStateException("Could not create a class loader for ${file.name}")
        }
        return loaders
    }

    /**
     * Loads every dex of the archive from memory. `InMemoryDexClassLoader` takes dex buffers, so
     * nothing is written to disk and Android cannot reject the plugin as a writable or stale dex.
     */
    private fun inMemoryLoader(context: Context, file: File): ClassLoader {
        val dexes = readDexEntries(file)
        if (dexes.isEmpty()) throw IllegalStateException("Plugin archive has no classes.dex")
        Logger.log("CloudStream: ${file.name} ships ${dexes.size} dex file(s)")
        val buffers = dexes.map { bytes ->
            ByteBuffer.allocateDirect(bytes.size).apply {
                put(bytes)
                position(0)
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            InMemoryDexClassLoader(buffers.toTypedArray(), context.classLoader)
        } else {
            // API 26 only accepts a single buffer; multi-dex plugins fall back to the file loaders.
            InMemoryDexClassLoader(buffers.first(), context.classLoader)
        }
    }

    private fun repackedDexLoader(context: Context, file: File): ClassLoader {
        val jar = extractDexJar(context, file)
        val oat = File(context.codeCacheDir, "cloudstream-oat").apply { mkdirs() }
        return DexClassLoader(
            jar.absolutePath,
            oat.absolutePath,
            null,
            context.classLoader,
        )
    }

    /**
     * Copies every dex of the archive into one jar named `classes.dex`, `classes2.dex`, ... so ART
     * sees all of them. A copy left writable by an earlier build is thrown away and rebuilt, and
     * the finished jar is marked read-only: Android 14+ refuses to load a writable dex.
     */
    private fun extractDexJar(context: Context, file: File): File {
        val dir = File(context.codeCacheDir, "cloudstream-dex").apply { mkdirs() }
        val base = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val stamp = "${file.length()}-${file.lastModified()}"
        val jar = File(dir, "$base-$stamp.jar")
        if (jar.isFile && jar.length() > 0 && !jar.canWrite()) return jar
        // Older builds of the same plugin are useless once this one is extracted.
        dir.listFiles()?.filter { it.name.startsWith("$base-") }?.forEach { it.delete() }
        val dexes = readDexEntries(file)
        if (dexes.isEmpty()) throw IllegalStateException("Plugin archive has no classes.dex")
        ZipOutputStream(jar.outputStream()).use { zip ->
            dexes.forEachIndexed { index, bytes ->
                val name = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        if (jar.length() <= 0L) throw IllegalStateException("Extracted plugin dex is empty")
        if (jar.canWrite() && !jar.setReadOnly()) {
            throw IllegalStateException(
                "Could not make the extracted plugin dex read-only, Android blocks writable dex files"
            )
        }
        return jar
    }

    /** Every dex entry of the archive, in `classes.dex`, `classes2.dex`, ... order. */
    private fun readDexEntries(file: File): List<ByteArray> =
        ZipFile(file).use { zip ->
            zip.entries().toList()
                .filter { !it.isDirectory && DEX_ENTRY.matches(it.name) }
                .sortedBy { dexEntryNumber(it.name) }
                .map { entry -> zip.getInputStream(entry).use { it.readBytes() } }
        }

    private fun dexEntryNumber(name: String): Int =
        DEX_ENTRY.matchEntire(name)?.groupValues?.get(1)
            ?.toIntOrNull() ?: 1

    private val DEX_ENTRY = Regex("classes(\\d*)\\.dex")
}
