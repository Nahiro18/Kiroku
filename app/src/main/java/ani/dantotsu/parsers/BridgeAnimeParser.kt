package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.util.Logger
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video as AniyomiVideo
import io.kiroku.runtime.bridge.errors.ExtensionBridgeException
import io.kiroku.runtime.ipc.Anime
import io.kiroku.runtime.ipc.Episode as RuntimeEpisode
import io.kiroku.runtime.ipc.Extension
import io.kiroku.runtime.ipc.ExtensionSourceInfo
import io.kiroku.runtime.ipc.StreamSource
import kotlinx.coroutines.CancellationException
import okhttp3.Headers

/**
 * Exposes one source of an extension executed by the Kiroku Extension Runtime as a Kiroku
 * [AnimeParser], so runtime extensions behave like every other anime source.
 *
 * The runtime owns the extension code and its network stack; this class only translates Kiroku
 * models to the bridge protocol and back.
 */
class BridgeAnimeParser(
    private val extension: Extension,
    private val source: ExtensionSourceInfo,
) : AnimeParser() {

    private val extensionId: String = extension.id
    private val sourceId: String? = source.id.ifBlank { null }

    override val name: String = source.name.ifBlank { extension.metadata.name }
    override val saveName: String = "Runtime: $name"
    override val hostUrl: String = source.baseUrl.orEmpty()
    override val isNSFW: Boolean = extension.metadata.isNsfw
    override val language: String =
        source.language?.takeIf { it.isNotBlank() }
            ?: extension.metadata.language?.takeIf { it.isNotBlank() }
            ?: "English"
    override val allowsPreloading: Boolean = false

    override suspend fun search(query: String): List<ShowResponse> = guarded("search", emptyList()) {
        ExtensionRuntime.search(extensionId, query, sourceId)
            .mapNotNull { anime -> anime.toShowResponse() }
    }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime,
    ): List<Episode> = guarded("episodes", emptyList()) {
        ExtensionRuntime.episodes(extensionId, animeLink, sourceId)
            .mapIndexedNotNull { index, episode -> episode.toEpisode(index) }
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode,
    ): List<VideoServer> = guarded("streams", emptyList()) {
        ExtensionRuntime.extractStreams(extensionId, episodeLink, sourceId)
            .mapNotNull { stream -> stream.toVideoServer() }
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
    } catch (e: ExtensionBridgeException) {
        Logger.log("Runtime '$name' $operation failed [${e.code}]: ${e.message}")
        fallback
    } catch (t: Throwable) {
        Logger.log("Runtime '$name' $operation failed: ${t.message}")
        fallback
    }

    private fun Anime.toShowResponse(): ShowResponse? {
        val link = url?.takeIf { it.isNotBlank() } ?: id.takeIf { it.isNotBlank() } ?: return null
        return ShowResponse(
            name = title,
            link = link,
            coverUrl = FileUrl(coverUrl.orEmpty(), emptyMap()),
        )
    }

    private fun RuntimeEpisode.toEpisode(index: Int): Episode? {
        val link = url?.takeIf { it.isNotBlank() } ?: id.takeIf { it.isNotBlank() } ?: return null
        val number = episodeNumber?.let { value ->
            if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()
        } ?: (index + 1).toString()
        val episodeName = name
        val episodeNumberValue = episodeNumber
        return Episode(
            number = number,
            link = link,
            title = episodeName.ifBlank { "Episode $number" },
            thumbnail = FileUrl.get(thumbnailUrl),
            description = description,
            isFiller = filler,
            sEpisode = SEpisode.create().apply {
                this.url = link
                this.name = episodeName
                episodeNumberValue?.let { this.episode_number = it.toFloat() }
            },
        )
    }

    private fun StreamSource.toVideoServer(): VideoServer? {
        val link = url.takeIf { it.isNotBlank() } ?: return null
        val headers = buildMap {
            putAll(this@toVideoServer.headers)
            referer?.takeIf { it.isNotBlank() }?.let { put("Referer", it) }
            userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
        }
        val resolution = qualityValue?.takeIf { it in 1..4320 }
            ?: Regex("""\d+""").find(quality.orEmpty())?.value?.toIntOrNull()
                ?.takeIf { it in 1..4320 }
        val label = buildString {
            val serverName = server?.takeIf { it.isNotBlank() }
            val streamTitle = title?.takeIf { it.isNotBlank() }
            if (serverName != null) append(serverName)
            if (streamTitle != null && streamTitle != serverName) {
                if (isNotEmpty()) append(" • ")
                append(streamTitle)
            }
            if (isEmpty() && resolution != null) append("${resolution}p")
            if (isEmpty()) append("Runtime")
        }
        val subtitleTracks = subtitles.filter { it.url.isNotBlank() }.map { subtitle ->
            Track(subtitle.url, subtitle.label ?: subtitle.language ?: "Unknown")
        }
        val audioTrackList = audioTracks.mapNotNull { track ->
            val trackUrl = track.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Track(trackUrl, track.label ?: track.language ?: "Audio")
        }
        val aniyomiHeaders = Headers.Builder().apply {
            headers.forEach { (key, value) -> add(key, value) }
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
            embed = FileUrl(link, headers),
            video = video,
        )
    }
}
