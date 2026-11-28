package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.util.Logger
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video as AniyomiVideo
import io.chibi.bridge.models.Episode as RuntimeEpisode
import io.chibi.bridge.models.Media
import io.chibi.bridge.models.Source
import io.chibi.bridge.models.Video as RuntimeVideo
import kotlinx.coroutines.CancellationException
import okhttp3.Headers

/**
 * Exposes a source installed in the Chibi Extension Runtime as a Kiroku [AnimeParser], so runtime
 * extensions behave like every other anime source.
 *
 * The runtime host owns the extension code and its network stack; this class only translates Kiroku
 * models to the bridge protocol and back.
 */
class BridgeAnimeParser(private val source: Source) : AnimeParser() {

    private val sourceId: String = source.id

    override val name: String = source.name
    override val saveName: String = "Runtime: $name"
    override val hostUrl: String = source.baseUrl
    override val isNSFW: Boolean = source.isNsfw
    override val language: String = source.lang.takeIf { it.isNotBlank() } ?: "English"
    override val allowsPreloading: Boolean = false

    override suspend fun search(query: String): List<ShowResponse> = guarded("search", emptyList()) {
        ExtensionRuntime.search(sourceId, query).list.mapNotNull { media -> media.toShowResponse() }
    }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime,
    ): List<Episode> = guarded("episodes", emptyList()) {
        ExtensionRuntime.detail(sourceId, Media(url = animeLink))
            .episodes
            .mapIndexedNotNull { index, episode -> episode.toEpisode(index) }
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode,
    ): List<VideoServer> = guarded("streams", emptyList()) {
        ExtensionRuntime.videos(sourceId, RuntimeEpisode(url = episodeLink))
            .mapNotNull { video -> video.toVideoServer() }
    }

    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor =
        VideoServerPassthrough(server)

    private suspend fun <T> guarded(
        operation: String,
        fallback: T,
        block: suspend () -> T,
    ): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Logger.log("Runtime '$name' $operation failed: ${t.message}")
        fallback
    }

    private fun Media.toShowResponse(): ShowResponse? {
        val link = url?.takeIf { it.isNotBlank() } ?: return null
        return ShowResponse(
            name = title?.takeIf { it.isNotBlank() } ?: link,
            link = link,
            coverUrl = FileUrl(cover.orEmpty(), emptyMap()),
        )
    }

    private fun RuntimeEpisode.toEpisode(index: Int): Episode? {
        val link = url?.takeIf { it.isNotBlank() }
            ?: name?.takeIf { it.isNotBlank() }
            ?: return null
        val number = episodeNumber.takeIf { it.isNotBlank() } ?: (index + 1).toString()
        val episodeName = name?.takeIf { it.isNotBlank() }
        return Episode(
            number = number,
            link = link,
            title = episodeName ?: "Episode $number",
            thumbnail = FileUrl.get(thumbnail),
            description = description,
            isFiller = filler ?: false,
            sEpisode = SEpisode.create().apply {
                this.url = link
                this.name = episodeName ?: "Episode $number"
                number.toFloatOrNull()?.let { this.episode_number = it }
            },
        )
    }

    private fun RuntimeVideo.toVideoServer(): VideoServer? {
        val link = url.takeIf { it.isNotBlank() } ?: return null
        val headerMap = headers.orEmpty()
        val resolution = Regex("""\d+""").find(quality)?.value?.toIntOrNull()
            ?.takeIf { it in 1..4320 }
        val label = title?.takeIf { it.isNotBlank() }
            ?: quality.takeIf { it.isNotBlank() }
            ?: "Runtime"
        val subtitleTracks = subtitles.mapNotNull { track ->
            val file = track.file?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Track(file, track.label ?: "Subtitle")
        }
        val audioTrackList = audios.mapNotNull { track ->
            val file = track.file?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Track(file, track.label ?: "Audio")
        }
        val aniyomiHeaders = Headers.Builder().apply {
            headerMap.forEach { (key, value) -> add(key, value) }
        }.build()
        val video = AniyomiVideo(
            videoUrl = link,
            videoTitle = label,
            resolution = resolution,
            headers = aniyomiHeaders,
            subtitleTracks = subtitleTracks,
            audioTracks = audioTrackList,
        )
        return VideoServer(
            name = label,
            embed = FileUrl(link, headerMap),
            video = video,
        )
    }
}
