package ani.dantotsu.parsers

import ani.dantotsu.Lazier
import ani.dantotsu.cloudstream.CloudstreamAnimeParser
import ani.dantotsu.cloudstream.CloudstreamExtensionManager
import ani.dantotsu.currContext
import ani.dantotsu.lazyList
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import com.lagradost.cloudstream3.MainAPI
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

object AnimeSources : WatchSources() {
    @Volatile
    override var list: List<Lazier<BaseParser>> = emptyList()
    var pinnedAnimeSources: List<String> = emptyList()
    @Volatile
    var isInitialized = false

    private var latestExtensions: List<AnimeExtension.Installed> = emptyList()
    private var cloudstreamProviders: List<MainAPI> = emptyList()
    private var cloudstreamJob: Job? = null

    suspend fun init(fromExtensions: StateFlow<List<AnimeExtension.Installed>>) {
        pinnedAnimeSources =
            PrefManager.getNullableVal<List<String>>(PrefName.AnimeSourcesOrder, null)
                ?: emptyList()

        // Cloudstream plugins load in the background, so their sources follow their own flow.
        currContext()?.let { CloudstreamExtensionManager.init(it) }

        // Initialize with the first value from StateFlow
        val initialExtensions = fromExtensions.first()
        latestExtensions = initialExtensions
        list = buildParserList(initialExtensions)
        isInitialized = true

        if (cloudstreamJob == null) {
            cloudstreamJob = CoroutineScope(Dispatchers.Main).launch {
                CloudstreamExtensionManager.providers.collect { providers ->
                    cloudstreamProviders = providers
                    list = buildParserList(latestExtensions)
                }
            }
        }

        // Update as StateFlow emits new values
        fromExtensions.collect { extensions ->
            latestExtensions = extensions
            list = buildParserList(extensions)
        }
    }

    private fun buildParserList(
        extensions: List<AnimeExtension.Installed>
    ): List<Lazier<BaseParser>> {
        val cloudstream: List<Lazier<BaseParser>> = cloudstreamProviders.map { api ->
            Lazier<BaseParser>({ CloudstreamAnimeParser(api) }, api.name)
        }
        return sortPinnedAnimeSources(
            createParsersFromExtensions(extensions),
            pinnedAnimeSources
        ) + cloudstream + Lazier({ OfflineAnimeParser() }, "Downloaded")
    }

    fun performReorderAnimeSources() {
        list = sortPinnedAnimeSources(
            list.filter { it.name != "Downloaded" },
            pinnedAnimeSources
        ) + Lazier({ OfflineAnimeParser() }, "Downloaded")
    }

    private fun createParsersFromExtensions(extensions: List<AnimeExtension.Installed>): List<Lazier<BaseParser>> {
        return extensions.map { extension ->
            val name = extension.name
            Lazier({ DynamicAnimeParser(extension) }, name)
        }
    }

    private fun sortPinnedAnimeSources(
        sources: List<Lazier<BaseParser>>,
        pinnedAnimeSources: List<String>
    ): List<Lazier<BaseParser>> {
        val pinnedSourcesMap = sources.filter { pinnedAnimeSources.contains(it.name) }
            .associateBy { it.name }
        val orderedPinnedSources = pinnedAnimeSources.mapNotNull { name ->
            pinnedSourcesMap[name]
        }
        val unpinnedSources = sources.filterNot { pinnedAnimeSources.contains(it.name) }
        return orderedPinnedSources + unpinnedSources
    }
}


object HAnimeSources : WatchSources() {
    private val aList: List<Lazier<BaseParser>> = lazyList(
    )

    override val list = listOf(aList, AnimeSources.list).flatten()
}
