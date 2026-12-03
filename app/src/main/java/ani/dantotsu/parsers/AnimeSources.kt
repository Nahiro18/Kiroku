package ani.dantotsu.parsers

import ani.dantotsu.Lazier
import ani.dantotsu.cloudstream.CloudStreamRuntime
import ani.dantotsu.cloudstream.CloudStreamSourceAdapter
import ani.dantotsu.lazyList
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName

object AnimeSources : WatchSources() {
    override var list: List<Lazier<BaseParser>> = emptyList()
    var pinnedAnimeSources: List<String> = emptyList()

    @Volatile
    var isInitialized = false

    /**
     * Builds the anime source list.
     *
     * Aniyomi and CloudStream extensions are executed by the extension runtime host, so there
     * is no installed-extension flow to collect here: the runtime reports changes through
     * [refresh].
     */
    fun init() {
        if (isInitialized) return
        pinnedAnimeSources =
            PrefManager.getNullableVal<List<String>>(PrefName.AnimeSourcesOrder, null)
                ?: emptyList()
        list = buildSourceList()
        isInitialized = true
    }

    /**
     * Rebuilds the source list after a CloudStream plugin or a runtime extension changed.
     */
    fun refresh() {
        if (!isInitialized) return
        list = buildSourceList()
    }

    private fun buildSourceList(): List<Lazier<BaseParser>> {
        val takenNames = mutableSetOf<String>()
        val cloudStream = createParsersFromCloudStream().map { source ->
            // Keep saved-source lookups unambiguous when both providers ship the same name.
            if (takenNames.add(source.name)) source
            else Lazier(source.factory, "${source.name} (CloudStream)")
        }
        val runtime = createParsersFromRuntime().map { source ->
            if (takenNames.add(source.name)) source
            else Lazier(source.factory, "${source.name} (Runtime)")
        }
        // The pinned source has to come first: the watch screen uses the first entry as the
        // default source for a show (and as index 0 in the picker), so the pin in the Sources
        // screen only means "use this one by default" if the order is applied here, also after
        // every rebuild. It mirrors MangaSources.
        return sortPinnedAnimeSources(cloudStream + runtime, pinnedAnimeSources) +
            Lazier({ OfflineAnimeParser() }, "Downloaded")
    }

    fun performReorderAnimeSources() {
        // Remove the downloaded source from the list to avoid duplicates
        list = list.filter { it.name != "Downloaded" }
        list = sortPinnedAnimeSources(list, pinnedAnimeSources) + Lazier(
            { OfflineAnimeParser() },
            "Downloaded"
        )
    }

    private fun createParsersFromCloudStream(): List<Lazier<BaseParser>> {
        return CloudStreamRuntime.providers.value.map { provider ->
            Lazier({ CloudStreamSourceAdapter(provider) }, provider.name)
        }
    }

    /**
     * Extensions executed by the extension runtime host. The runtime keeps the packages, so
     * this only reads its current extension list. The Tachiyomi engine switch only chooses how
     * an extension is installed, never whether an installed one is offered as a source.
     */
    private fun createParsersFromRuntime(): List<Lazier<BaseParser>> =
        ExtensionRuntime.parsers()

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
