package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.util.Logger
import com.universalruntime.core.model.Episode as RuntimeEpisode
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.VideoSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video as AniyomiVideo
import kotlinx.coroutines.CancellationException
import okhttp3.Headers

/**
 * Exposes a source installed in the AnymeX extension runtime as a Kiroku [AnimeParser], so runtime
 * extensions behave like every other anime source.
 *
 * The runtime owns the extension code and its network stack; this class only translates Kiroku
 * models into runtime calls and the returned maps into Kiroku models. Video URLs and their headers
 * are handed to the player exactly as the runtime's extractors produced them — nothing is proxied.
 */
class BridgeAnimeParser(private val source: ExtensionInfo) : AnimeParser() {

    override val name: String = source.name
    override val saveName: String = "Runtime: $name"
    override val hostUrl: String = source.baseUrl
    override val isNSFW: Boolean = source.isNsfw
    override val language: String = source.language.takeIf { it.isNotBlank() } ?: "English"
    override val allowsPreloading: Boolean = false

    /** Extension icon, shown by the source picker. */
    val iconUrl: String? = source.iconUrl?.takeIf { it.isNotBlank() }

    override suspend fun search(query: String): List<ShowResponse> = guarded("search", emptyList()) {
        ExtensionRuntime.search(source, query).items.mapNotNull { media -> media.toShowResponse() }
    }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime,
    ): List<Episode> = guarded("episodes", emptyList()) {
        ExtensionRuntime.detail(source, MediaItem(url = animeLink, title = sAnime.title))
            .episodes
            .mapIndexedNotNull { index, episode -> episode.toEpisode(index) }
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode,
    ): List<VideoServer> = guarded("streams", emptyList()) {
        ExtensionRuntime.videos(
            source,
            RuntimeEpisode(url = episodeLink, name = sEpisode.name, number = sEpisode.episode_number),
        ).mapNotNull { video -> video.toVideoServer() }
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
        // The watch screen can only say "nothing came up"; without this the reason the runtime
        // gave (a missing capability, a broken extension, a network error) was only in the log
        // while the screen still showed a message left over from another source.
        setUserText("$name: ${t.message ?: t.javaClass.simpleName}")
        fallback
    }

    private fun MediaItem.toShowResponse(): ShowResponse? {
        val link = url.takeIf { it.isNotBlank() } ?: return null
        val showName = title.takeIf { it.isNotBlank() } ?: link
        return ShowResponse(
            name = showName,
            link = link,
            coverUrl = FileUrl(cover.orEmpty(), emptyMap()),
            // Every source exposes an SAnime so episodes can be loaded and saved like the
            // Aniyomi-backed manga sources already do.
            sAnime = SAnime.create().apply {
                this.title = showName
                this.url = link
                this.thumbnail_url = cover?.takeIf { it.isNotBlank() }
            },
        )
    }

    private fun RuntimeEpisode.toEpisode(index: Int): Episode? {
        val link = url.takeIf { it.isNotBlank() }
            ?: name.takeIf { it.isNotBlank() }
            ?: return null
        // The runtime reports floats, so "1.0" has to become "1" here, not in every view.
        val number = number?.takeIf { it > 0f }?.toString()?.cleanEpisodeNumber()
            ?: (index + 1).toString()
        val episodeName = name.takeIf { it.isNotBlank() }
        return Episode(
            number = number,
            link = link,
            title = episodeName ?: "Episode $number",
            thumbnail = FileUrl.get(null),
            description = description,
            isFiller = false,
            sEpisode = SEpisode.create().apply {
                this.url = link
                this.name = episodeName ?: "Episode $number"
                number.toFloatOrNull()?.let { this.episode_number = it }
            },
        )
    }

    private fun VideoSource.toVideoServer(): VideoServer? {
        val link = url.takeIf { it.isNotBlank() } ?: return null
        val headerMap = headers
        val resolution = Regex("""\d+""").find(quality)?.value?.toIntOrNull()
            ?.takeIf { it in 1..4320 }
        val label = title.takeIf { it.isNotBlank() && it != "Default" }
            ?: quality.takeIf { it.isNotBlank() && it != "Default" }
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
