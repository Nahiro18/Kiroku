package ani.dantotsu.cloudstream

import ani.dantotsu.FileUrl
import ani.dantotsu.others.LanguageMapper
import ani.dantotsu.util.Logger
import ani.dantotsu.parsers.AnimeParser
import ani.dantotsu.parsers.Episode
import ani.dantotsu.parsers.ShowResponse
import ani.dantotsu.parsers.Subtitle
import ani.dantotsu.parsers.Video
import ani.dantotsu.parsers.VideoContainer
import ani.dantotsu.parsers.VideoExtractor
import ani.dantotsu.parsers.VideoServer
import ani.dantotsu.parsers.VideoType
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode

/**
 * Adapts one Cloudstream provider (a MainAPI instance of a loaded plugin) to the app's parser
 * interface, so its sources show up next to the Aniyomi sources and use the same player.
 *
 * Nothing of the Aniyomi extension system is touched: this class only calls the Cloudstream
 * provider and converts its data.
 */
class CloudstreamAnimeParser(
    private val api: MainAPI,
    private val pluginName: String? = null,
) : AnimeParser() {

    override val name: String = api.name

    /** Keys the saved match; kept apart from the Aniyomi sources. */
    override val saveName: String = "cloudstream:${api.name}"

    override val hostUrl: String = api.mainUrl

    override val language: String =
        runCatching { LanguageMapper.getLanguageName(api.lang) }.getOrDefault(api.lang)

    /** Links of the last loadLinks call, kept so the extractor can return them. */
    private val linksByUrl = HashMap<String, ExtractorLink>()
    private var lastSubtitles: List<SubtitleFile> = emptyList()

    override suspend fun search(query: String): List<ShowResponse> {
        val results = api.search(query) ?: return emptyList()
        return results.mapNotNull { result ->
            val link = result.url ?: return@mapNotNull null
            ShowResponse(
                name = result.name,
                link = link,
                coverUrl = FileUrl(result.posterUrl ?: defaultImage),
                extra = mutableMapOf("cloudstream" to (pluginName ?: api.name)),
                // The app only asks a parser for its episodes when the search result carries an
                // SAnime, so every Cloudstream result must have one too.
                sAnime = sAnimeFor(result.name, link, result.posterUrl),
            )
        }
    }

    private fun sAnimeFor(name: String, link: String, coverUrl: String?): SAnime =
        SAnime.create().apply {
            title = name
            url = link
            thumbnail_url = coverUrl
        }

    /** Results saved by an older build have no SAnime; give them one so episodes load. */
    override suspend fun loadSavedShowResponse(mediaId: Int): ShowResponse? {
        val saved = super.loadSavedShowResponse(mediaId) ?: return null
        if (saved.sAnime != null) return saved
        return saved.copy(sAnime = sAnimeFor(saved.name, saved.link, saved.coverUrl.url))
    }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime,
    ): List<Episode> {
        val response = try {
            api.load(animeLink)
        } catch (t: Throwable) {
            Logger.log("Cloudstream: ${api.name} load threw for $animeLink: ${t.javaClass.simpleName}: ${t.message}")
            null
        } ?: return emptyList()
        val episodes: List<com.lagradost.cloudstream3.Episode> = when (response) {
            // Most anime providers use this type. Its episodes are grouped by sub/dub, so the
            // map must be flattened; reading only TvSeriesLoadResponse gave one false episode.
            is AnimeLoadResponse -> {
                val byStatus = response.episodes
                byStatus[DubStatus.Subbed].orEmpty()
                    .ifEmpty { byStatus[DubStatus.Dubbed].orEmpty() }
                    .ifEmpty { byStatus.values.flatten() }
            }
            is TvSeriesLoadResponse -> response.episodes
            else -> emptyList()
        }
        if (episodes.isEmpty()) {
            // A series without released episodes has nothing to play. Never invent one:
            // its link would be the series page and no server would come from it.
            if (response is AnimeLoadResponse || response is TvSeriesLoadResponse) {
                Logger.log("Cloudstream: ${api.name} has no episodes for $animeLink")
                return emptyList()
            }
            // A movie has no episode list: the title itself is the playable entry, and its
            // playable link is dataUrl, not the page url.
            val url = when (response) {
                is MovieLoadResponse -> response.dataUrl
                else -> response.url
            }
            if (url.isNullOrBlank()) {
                Logger.log("Cloudstream: ${api.name} has no playable link for $animeLink")
                return emptyList()
            }
            val sEpisode = SEpisode.create().apply {
                this.url = url
                name = response.name.orEmpty().ifBlank { "1" }
                episode_number = 1f
            }
            return listOf(Episode(number = "1", link = url, title = response.name, sEpisode = sEpisode))
        }
        Logger.log("Cloudstream: ${api.name} returned ${episodes.size} episodes for $animeLink")
        return episodes.mapIndexed { index, episode ->
            val number = episode.episode?.toString()
                ?: episode.name?.takeIf { it.isNotBlank() }
                ?: (index + 1).toString()
            // An episode without its own data link is played through the series page.
            val data = (episode.data as String?)?.takeIf { it.isNotBlank() } ?: animeLink
            val sEpisode = SEpisode.create().apply {
                url = data
                name = episode.name.orEmpty().ifBlank { number }
                episode_number = episode.episode?.toFloat() ?: (index + 1).toFloat()
                summary = episode.description
                preview_url = episode.posterUrl
            }
            Episode(
                number = number,
                link = data,
                title = episode.name,
                thumbnail = episode.posterUrl ?: "",
                description = episode.description,
                sEpisode = sEpisode,
            )
        }
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode,
    ): List<VideoServer> {
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()
        val started = try {
            api.loadLinks(
                data = episodeLink,
                isCasting = false,
                subtitleCallback = { subtitles += it },
                callback = { links += it },
            )
        } catch (t: Throwable) {
            Logger.log("Cloudstream: ${api.name} loadLinks threw for $episodeLink: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
        if (links.isEmpty()) {
            Logger.log("Cloudstream: ${api.name} returned no video servers for $episodeLink (started=$started)")
            return emptyList()
        }
        lastSubtitles = subtitles
        return links.mapNotNull { link ->
            val url = link.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            linksByUrl[url] = link
            VideoServer(
                name = link.name.ifBlank { link.source.ifBlank { name } },
                embed = FileUrl(url, link.getAllHeaders()),
            )
        }.distinctBy { it.embed.url }
    }

    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor? {
        val link = linksByUrl[server.embed.url] ?: return null
        return CloudstreamVideoExtractor(server, listOf(link), lastSubtitles)
    }

    private class CloudstreamVideoExtractor(
        override val server: VideoServer,
        private val links: List<ExtractorLink>,
        private val subtitleFiles: List<SubtitleFile>,
    ) : VideoExtractor() {
        override suspend fun extract(): VideoContainer = VideoContainer(
            videos = links.map { it.toVideo() },
            subtitles = subtitleFiles.mapNotNull { subtitle ->
                subtitle.url?.takeIf { it.isNotBlank() }?.let {
                    Subtitle(language = subtitle.lang.ifBlank { "Unknown" }, url = it)
                }
            },
        )
    }
}

private fun ExtractorLink.toVideo(): Video = Video(
    quality = quality.takeIf { it > 0 },
    format = when (type) {
        ExtractorLinkType.M3U8 -> VideoType.M3U8
        ExtractorLinkType.DASH -> VideoType.DASH
        else -> VideoType.CONTAINER
    },
    file = FileUrl(url, getAllHeaders()),
    size = null,
)
