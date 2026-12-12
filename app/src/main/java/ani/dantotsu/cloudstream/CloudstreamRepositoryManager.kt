package ani.dantotsu.cloudstream

import android.content.Context
import ani.dantotsu.Mapper
import eu.kanade.tachiyomi.network.NetworkHelper
import uy.kohesive.injekt.injectLazy
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * Cloudstream repository handling, independent of the Aniyomi repositories.
 *
 * A repository is a repo.json file that points at one or more plugins.json lists (the official
 * Cloudstream format). Only the URLs the user adds are stored; nothing is added by default.
 * The manifests are fetched again when the extension lists are refreshed.
 */
object CloudstreamRepositoryManager {

    /** Shortcode "megarepo": the official Mega repository that lists the known repositories. */
    const val MEGA_REPO = "https://raw.githubusercontent.com/self-similarity/MegaRepo/builds/repo.json"

    /** The only official Cloudstream repository. */
    const val OFFICIAL_REPO = "https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json"

    private val SHORTCODES = mapOf(
        "megarepo" to MEGA_REPO,
        "mega" to MEGA_REPO,
        "official" to OFFICIAL_REPO,
        "recloudstream" to OFFICIAL_REPO,
    )

    /** The repository URLs the user added, in the order they were added. */
    fun repositories(): List<String> {
        val stored: Set<String> = PrefManager.getVal(PrefName.CloudstreamExtensionRepos)
        return stored.toList()
    }

    /**
     * Older builds added the Mega and the official repository on first start. Users must add
     * their own repositories, so remove those two once when the user did not change the list.
     */
    fun removeSeededDefaults() {
        if (PrefManager.getVal<Boolean>(PrefName.CloudstreamReposSeeded)) return
        val current: Set<String> = PrefManager.getVal(PrefName.CloudstreamExtensionRepos)
        if (current == setOf(MEGA_REPO, OFFICIAL_REPO)) {
            PrefManager.setVal(PrefName.CloudstreamExtensionRepos, emptySet<String>())
        }
        PrefManager.setVal(PrefName.CloudstreamReposSeeded, true)
    }

    /**
     * Turns user input into a repo.json URL. Accepts a full link, a github.com link, a
     * `user/repo` path, or a known shortcode.
     */
    fun resolveUrl(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        SHORTCODES[text.lowercase()]?.let { return it }
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) return text
        if (text.startsWith("cloudstreamrepo://", true)) {
            val rest = text.substringAfter("cloudstreamrepo://")
            return if (rest.startsWith("http", true)) rest else "https://$rest"
        }
        if (text.startsWith("github.com/", true)) {
            val raw = "https://" + text.removePrefix("github.com/").removePrefix("GitHub.com/")
            return raw
        }
        if (Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(text)) {
            return "https://raw.githubusercontent.com/$text/builds/repo.json"
        }
        return null
    }

    /**
     * Adds a repository. Returns null when the link does not resolve or does not read as a
     * repository manifest.
     */
    suspend fun addRepository(input: String): CloudstreamRepository? {
        val url = resolveUrl(input) ?: return null
        val repo = runCatching { parseRepository(url) }.getOrElse {
            Logger.log("Cloudstream: cannot read $url: ${it.message}")
            return null
        }
        val current = repositories().toMutableList()
        if (!current.contains(url)) current.add(url)
        PrefManager.setVal(PrefName.CloudstreamExtensionRepos, current.toSet())
        return repo
    }

    /** Removes a repository and the plugins that came from it. */
    fun removeRepository(context: Context, url: String) {
        val current = repositories().toMutableList()
        current.remove(url)
        PrefManager.setVal(PrefName.CloudstreamExtensionRepos, current.toSet())
        CloudstreamExtensionManager.removePluginsOfRepository(context, url)
        File(pluginDirectory(context), sanitize(url)).deleteRecursively()
    }

    suspend fun parseRepository(url: String): CloudstreamRepository {
        val text = fetchText(url)
        return Mapper.json.decodeFromString(CloudstreamRepository.serializer(), text)
    }

    /** Reads every plugin of every added repository. */
    suspend fun fetchPlugins(): List<CloudstreamPluginEntry> {
        val entries = mutableListOf<CloudstreamPluginEntry>()
        for (repoUrl in repositories()) {
            try {
                val repo = parseRepository(repoUrl)
                val repoName = repo.name?.takeIf { it.isNotBlank() } ?: repoUrl
                for (listUrl in repo.pluginLists) {
                    val absolute = resolve(repoUrl, listUrl)
                    val plugins = try {
                        val text = fetchText(absolute)
                        Mapper.json.decodeFromString(
                            ListSerializer(CloudstreamPlugin.serializer()), text,
                        )
                    } catch (t: Throwable) {
                        Logger.log("Cloudstream: cannot read $absolute: ${t.message}")
                        emptyList()
                    }
                    plugins.forEach { plugin ->
                        entries += CloudstreamPluginEntry(
                            plugin = plugin,
                            repositoryUrl = repoUrl,
                            repositoryName = repoName,
                        )
                    }
                }
            } catch (t: Throwable) {
                Logger.log("Cloudstream: cannot read repository $repoUrl: ${t.message}")
            }
        }
        return entries.distinctBy { it.key }
    }

    /** Where downloaded plugins of this repository live. */
    fun pluginDirectory(context: Context): File =
        File(context.filesDir, "Cloudstream/Extensions")

    internal fun resolve(base: String, reference: String): String =
        runCatching { URI(base).resolve(reference).toString() }.getOrDefault(reference)

    internal fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.ifBlank { "repo" }.take(80)
    }

    internal suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Kiroku")
            .build()
        CloudstreamNetwork.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body.string()
        }
    }
}
