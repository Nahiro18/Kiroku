package ani.dantotsu.runtime

import android.content.Context
import ani.dantotsu.App
import ani.dantotsu.Lazier
import ani.dantotsu.parsers.BaseParser
import ani.dantotsu.parsers.KotatsuMangaParser
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PageSource
import com.universalruntime.core.model.PagedResult
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.zip.ZipFile

/**
 * Kotatsu manga sources.
 *
 * Kotatsu parsers are plain `.jar` plugins compiled against `kotatsu-parsers`. The Kiroku
 * Extension Runtime owns the Kotatsu bridge: it scans a folder for jars and executes them in its
 * own process, so Kiroku only stores the files and turns the resulting sources into
 * [KotatsuMangaParser]s. That is why Kotatsu parsers can be added and removed here without an
 * APK install, exactly like the runtime's Aniyomi extensions.
 */
object KotatsuRuntime {
    private val networkHelper: NetworkHelper by lazy { Injekt.get() }

    private val _sources = MutableStateFlow<List<ExtensionInfo>>(emptyList())
    val sources: StateFlow<List<ExtensionInfo>> = _sources.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /**
     * Kotatsu is its own manga engine and only its own switch decides whether it runs.
     *
     * It used to also require the Tachiyomi switch, so turning the Aniyomi engine off silently
     * removed every Kotatsu parser as well, even though the runtime host they need is always
     * loaded.
     */
    val isEnabled: Boolean
        get() = runCatching {
            PrefManager.getVal<Boolean>(PrefName.EngineKotatsu)
        }.getOrDefault(true)

    private fun context(): Context? = App.instance ?: App.context

    /** Folder the runtime's Kotatsu loader scans for parser jars. */
    val extensionsDir: File
        get() = File(
            context()?.filesDir ?: error("Kotatsu sources need an application context"),
            "kotatsu",
        )

    fun clearMessage() {
        _message.value = null
    }

    /** One manga parser per Kotatsu parser installed in the runtime. */
    fun parsers(): List<Lazier<BaseParser>> {
        if (!isEnabled) return emptyList()
        return _sources.value.map { source ->
            Lazier<BaseParser>({ KotatsuMangaParser(source) }, source.name)
        }
    }

    /**
     * Connects the runtime (if needed) and re-reads the parsers installed on disk.
     *
     * The parsers are listed even while the Kotatsu engine is switched off, so the Sources
     * screen never reports installed parsers as missing; only [parsers] is engine-gated.
     */
    suspend fun refresh(): List<ExtensionInfo> {
        _busy.value = true
        return try {
            withContext(Dispatchers.IO) { extensionsDir.mkdirs() }
            val listed = ExtensionRuntime.kotatsuExtensions().sortedBy { it.name.lowercase() }
            _sources.value = listed
            clearMessage()
            Logger.log("Kotatsu: ${listed.size} parsers loaded")
            listed
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _sources.value = emptyList()
            _message.value = t.message ?: t.javaClass.simpleName
            Logger.log("Kotatsu: could not list parsers: ${_message.value}")
            emptyList()
        } finally {
            _busy.value = false
        }
    }

    /**
     * Downloads a Kotatsu parser jar into the folder the runtime scans.
     *
     * @return the sources the new jar contributes (empty when the jar exposes none).
     */
    suspend fun install(url: String): List<ExtensionInfo> {
        val file = withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            val bytes = networkHelper.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                response.body.bytes()
            }
            if (bytes.isEmpty()) error("The download is empty")
            val dir = extensionsDir.apply { mkdirs() }
            val remoteName = url.substringAfterLast('/').substringBefore('?')
            val name = remoteName.takeIf { it.endsWith(".jar", ignoreCase = true) }
                ?: "kotatsu-${Integer.toHexString(url.hashCode())}.jar"
            val target = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            target.writeBytes(bytes)
            if (!isJar(target)) {
                target.delete()
                error("That link is not a Kotatsu parser jar")
            }
            target
        }
        Logger.log("Kotatsu: installed ${file.name}")
        val listed = refresh()
        return listed.filter { source ->
            source.packageName?.contains(file.nameWithoutExtension, ignoreCase = true) == true
        }
    }

    /**
     * Removes the jar that provides [source] and re-reads the installed parsers.
     *
     * The loader does not report which file a source came from, so each jar is hidden in turn until
     * the source disappears; with a handful of parsers this is cheap and always exact.
     */
    suspend fun uninstall(source: ExtensionInfo): Boolean = withContext(Dispatchers.IO) {
        val jars = extensionsDir.listFiles { file -> file.extension.equals("jar", true) }
            ?: return@withContext false
        for (jar in jars) {
            val hidden = File(extensionsDir, jar.name + ".disabled")
            if (!jar.renameTo(hidden)) continue
            val stillThere = runCatching {
                ExtensionRuntime.kotatsuExtensions().any { it.sourceId == source.sourceId }
            }.getOrDefault(true)
            if (!stillThere) {
                hidden.delete()
                refresh()
                return@withContext true
            }
            hidden.renameTo(jar)
        }
        refresh()
        false
    }

    private fun isJar(file: File): Boolean =
        runCatching { ZipFile(file).use { it.entries().hasMoreElements() } }.getOrDefault(false)

    suspend fun search(source: ExtensionInfo, query: String, page: Int = 1): PagedResult<MediaItem> =
        ExtensionRuntime.kotatsuSearch(source, query, page)

    suspend fun detail(source: ExtensionInfo, media: MediaItem): MediaDetails =
        ExtensionRuntime.kotatsuDetail(source, media)

    suspend fun pages(source: ExtensionInfo, chapterUrl: String, chapterName: String): List<PageSource> =
        ExtensionRuntime.kotatsuPages(source, chapterUrl, chapterName)

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/112.0.0.0 Mobile Safari/537.36"
}
