package ani.dantotsu.cloudstream

import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.Logger
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Manages CloudStream extension repositories independently from the Aniyomi/Manga/Novel
 * repository lists, so the two providers can never leak into each other.
 */
object CloudStreamRepositoryManager {
    private val networkHelper: NetworkHelper by lazy { Injekt.get() }

    private val _available = MutableStateFlow<List<CloudStreamPlugin>>(emptyList())
    val available = _available.asStateFlow()

    private val _installedCount = MutableStateFlow(0)
    val installedCount = _installedCount.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError = _lastError.asStateFlow()

    val repositories: Set<String>
        get() = PrefManager.getVal<Set<String>>(PrefName.CloudStreamExtensionRepos)

    /**
     * Index URLs to try for one repository input, in order:
     * a full index URL, a GitHub blob URL, a repository page (whose branch is inferred)
     * or the `owner/repo[/branch]` shorthand CloudStream itself accepts.
     */
    private fun repositoryCandidates(input: String): List<String> {
        var value = input.trim()
        if (value.isEmpty()) return emptyList()
        value = value.replace("https://github.com/", "https://raw.githubusercontent.com/")
            .replace("/blob/", "/")
            .trimEnd('/')
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            val parts = value.split("/").filter { it.isNotBlank() }
            val owner = parts.getOrNull(0) ?: return emptyList()
            val repo = parts.getOrNull(1) ?: return emptyList()
            val branch = parts.getOrNull(2) ?: "builds"
            value = "https://raw.githubusercontent.com/$owner/$repo/$branch"
        }
        // A full index URL keeps its file name; a repository URL is probed for both index names.
        val isIndexFile = value.endsWith(".json")
        val base = if (isIndexFile) value.substringBeforeLast('/') else value
        val fileNames = if (isIndexFile) {
            listOf(value.removePrefix("$base/"))
        } else {
            listOf("plugins.json", "plugins.min.json")
        }
        val bases = mutableListOf(base)
        if (base.contains("raw.githubusercontent.com")) {
            val parts = base.removePrefix("https://raw.githubusercontent.com/")
                .split("/")
                .filter { it.isNotBlank() }
            // owner/repo without a branch: CloudStream publishes its index on the builds branch
            if (parts.size == 2) {
                listOf("builds", "master", "main", "repo").forEach { bases.add("$base/$it") }
            }
        }
        return bases.flatMap { directory -> fileNames.map { "$directory/$it" } }.distinct()
    }

    /**
     * Best-guess index URL for [input]; keeps the first candidate so callers can show the URL.
     */
    fun normalizeRepositoryUrl(input: String): String =
        repositoryCandidates(input).firstOrNull() ?: input.trim()

    private fun candidateUrls(indexUrl: String): List<String> {
        val result = mutableListOf(indexUrl)
        if (indexUrl.endsWith("/plugins.json")) {
            result.add(indexUrl.removeSuffix("plugins.json") + "plugins.min.json")
        }
        val directory = indexUrl.substringBeforeLast('/', "")
        if (directory.isNotEmpty()) {
            result.add("$directory/repo.json")
        }
        return result.distinct()
    }

    private suspend fun fetchIndex(url: String): List<CloudStreamPlugin> {
        for (candidate in candidateUrls(url)) {
            try {
                val request = Request.Builder()
                    .url(candidate)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .build()
                networkHelper.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body.string()
                    if (body.isBlank()) return@use
                    val parsed = CloudStreamIndexParser.parse(body, url)
                    if (parsed.isNotEmpty()) return parsed
                }
            } catch (e: Exception) {
                Logger.log("CloudStream: failed to read $candidate: ${e.message}")
            }
        }
        return emptyList()
    }

    suspend fun refresh(): List<CloudStreamPlugin> = withContext(Dispatchers.IO) {
        _refreshing.value = true
        try {
            val repos = repositories.toList()
            val resolved = mutableListOf<String>()
            val all = mutableListOf<CloudStreamPlugin>()
            var lastFailure: String? = null
            for (repo in repos) {
                var entries = emptyList<CloudStreamPlugin>()
                var workingIndex: String? = null
                // A stored repository may be an old, broken index URL (a repository page
                // without its branch); try every candidate and migrate the entry.
                for (candidate in repositoryCandidates(repo)) {
                    entries = try {
                        fetchIndex(candidate)
                    } catch (e: Exception) {
                        lastFailure = e.message ?: "Unknown error"
                        emptyList()
                    }
                    if (entries.isNotEmpty()) {
                        workingIndex = candidate
                        break
                    }
                }
                if (workingIndex != null) {
                    resolved.add(workingIndex)
                    all.addAll(entries)
                } else {
                    resolved.add(repo)
                    lastFailure = lastFailure ?: "No extensions found at $repo"
                }
            }
            if (resolved.isNotEmpty() && resolved.toSet() != repos.toSet()) {
                PrefManager.setVal(PrefName.CloudStreamExtensionRepos, resolved.toSet())
            }
            // One extension may exist in several repositories; keep the newest build.
            val deduplicated = all
                .groupBy { it.internalName.lowercase() }
                .mapNotNull { (_, plugins) ->
                    plugins.filter { it.url.isNotBlank() }.maxByOrNull { it.version }
                }
                .sortedBy { it.displayName.lowercase() }
            _available.value = deduplicated
            _lastError.value = if (deduplicated.isEmpty() && repos.isNotEmpty()) lastFailure else null
            deduplicated
        } finally {
            _refreshing.value = false
        }
    }

    /**
     * Adds [input] after resolving it to an index that actually lists plugins.
     * Returns false when no candidate exposes a CloudStream index.
     */
    suspend fun addRepository(input: String): Boolean = withContext(Dispatchers.IO) {
        for (candidate in repositoryCandidates(input)) {
            val entries = fetchIndex(candidate)
            if (entries.isNotEmpty()) {
                val current = repositories
                if (!current.contains(candidate)) {
                    PrefManager.setVal(PrefName.CloudStreamExtensionRepos, current + candidate)
                }
                refresh()
                return@withContext true
            }
        }
        false
    }

    suspend fun removeRepository(url: String) {
        PrefManager.setVal(PrefName.CloudStreamExtensionRepos, repositories - url)
        refresh()
    }

    fun updateInstalledCount(count: Int) {
        _installedCount.value = count
    }

    fun clearError() {
        _lastError.value = null
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"
}
