package com.universalruntime.core.model

/**
 * Which upstream extension family a source belongs to.
 *
 * The upstream Android host reports anime sources with `itemType == 1` and manga with `itemType == 0`.
 * Novel extensions (LnReader/Legado/Tsundoku/iReader) are surfaced by the host through the manga
 * listing endpoint (`getInstalledMangaExtensions`) exactly like upstream's own Flutter layer does.
 */
enum class ExtensionKind {
    ANIME,
    MANGA,
    UNKNOWN,
}

/**
 * One *source* inside an installed extension package.
 *
 * Upstream returns one entry per source, not per package: `name` is the extension package name and
 * `sourceId` identifies the concrete source. `packageName` identifies the APK/extension bundle.
 */
data class ExtensionInfo(
    val sourceId: String,
    val name: String,
    val kind: ExtensionKind,
    val baseUrl: String = "",
    val language: String = "",
    val isNsfw: Boolean = false,
    val iconUrl: String? = null,
    val version: String? = null,
    val packageName: String? = null,
    val hasUpdate: Boolean = false,
    val isObsolete: Boolean = false,
    val isShared: Boolean = false,
    val isPrivate: Boolean = false,
    val supportsLatest: Boolean = false,
    val supportsPopular: Boolean = false,
)

/**
 * A media list entry (search / popular / latest result).
 *
 * [raw] keeps the upstream map so that it can be handed straight back to the host's detail call
 * without a lossy round trip through JSON.
 */
data class MediaItem(
    val url: String,
    val title: String,
    val cover: String? = null,
    val description: String? = null,
    val artist: String? = null,
    val author: String? = null,
    val genres: List<String> = emptyList(),
    val status: Int? = null,
    val backgroundUrl: String? = null,
    val extra: Map<String, Any?> = emptyMap(),
    val raw: Map<String, Any?>? = null,
)

data class MediaDetails(
    val title: String,
    val url: String,
    val cover: String? = null,
    val artist: String? = null,
    val author: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val status: Int? = null,
    val episodes: List<Episode> = emptyList(),
    val raw: Map<String, Any?>? = null,
)

/**
 * An episode (anime) or chapter (manga). Upstream uses one model for both.
 *
 * [number] is `null` when upstream reports `-1` (unknown). Keys accepted from the host are
 * `episode_number`/`episodeNumber`/`chapter_number`.
 */
data class Episode(
    val url: String,
    val name: String,
    val number: Float? = null,
    val season: Int? = null,
    val dateUpload: String? = null,
    val scanlator: String? = null,
    val description: String? = null,
    val raw: Map<String, Any?>? = null,
) {
    /**
     * The map shape the upstream host expects in `aniyomiGetVideoList` / `aniyomiGetPageList`.
     * Upstream reads exactly `name`, `url`, `episode_number` and `scanlator`.
     */
    fun toUpstreamEpisodeMap(): Map<String, Any?> = mapOf(
        "name" to name,
        "url" to url,
        "episode_number" to (number ?: 0f),
        "scanlator" to scanlator,
    )
}

data class PageSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val index: Int = 0,
)

data class Track(
    val file: String?,
    val label: String?,
)

/**
 * A resolved video source.
 *
 * [url] is the URL produced by the upstream extractor and is never rewritten, wrapped or proxied by
 * this SDK. [headers] (including cookies / referer / origin) are passed through untouched so a native
 * player can fetch the media directly.
 */
data class VideoSource(
    val url: String,
    val title: String = "Default",
    val quality: String = "Default",
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<Track> = emptyList(),
    val audios: List<Track> = emptyList(),
    val isM3u8: Boolean = false,
    val isDash: Boolean = false,
    val referer: String? = null,
    val extractorData: Any? = null,
    val qualityRank: Int? = null,
    val source: String? = null,
    val extra: Map<String, Any?> = emptyMap(),
) {
    /** Convenience value for `MediaItem`/`Media3` playback: URL plus request headers, unmodified. */
    fun toPlaybackRequest(): PlaybackRequest = PlaybackRequest(
        url = url,
        headers = headers,
        subtitles = subtitles,
    )
}

data class PlaybackRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<Track> = emptyList(),
) {
    /** This SDK never routes bytes: the player talks to the origin/extractor URL directly. */
    val isDirect: Boolean
        get() = URL_SCHEME.matches(url)

    private companion object {
        val URL_SCHEME = Regex("^(https?|rtmp|rtsp|magnet|file)://.*", RegexOption.IGNORE_CASE)
    }
}

/** A CloudStream provider registered in the upstream runtime. */
data class CloudStreamProvider(
    val apiName: String,
    val displayName: String,
    val mainUrl: String = "",
    val language: String = "",
    val pluginPath: String = "",
    val internalName: String = "",
    val iconUrl: String? = null,
    val hasSettings: Boolean = false,
    val raw: Map<String, Any?>? = null,
)

data class PagedResult<T>(
    val items: List<T>,
    val hasNextPage: Boolean,
) {
    companion object {
        fun <T> empty(): PagedResult<T> = PagedResult(emptyList(), false)
    }
}

/** A source preference exposed by an extension, as serialised by the upstream host. */
data class ExtensionPreference(
    val key: String,
    val title: String? = null,
    val summary: String? = null,
    val type: PreferenceType = PreferenceType.OTHER,
    val enabled: Boolean = true,
    val value: Any? = null,
    val entries: List<String> = emptyList(),
    val entryValues: List<String> = emptyList(),
)

enum class PreferenceType {
    LIST,
    MULTI_SELECT,
    SWITCH,
    TEXT,
    CHECKBOX,
    OTHER,
    ;

    companion object {
        fun fromUpstream(value: String?): PreferenceType = when (value?.lowercase()) {
            "list" -> LIST
            "multi_select" -> MULTI_SELECT
            "switch" -> SWITCH
            "text" -> TEXT
            "checkbox" -> CHECKBOX
            else -> OTHER
        }
    }
}

/** A search filter (and its current state) exposed by an Aniyomi/Kotatsu style source. */
data class FilterDescriptor(
    val name: String,
    val type: String,
    val state: Any? = null,
    val values: List<String> = emptyList(),
    val raw: Map<String, Any?>? = null,
)

/** Information about the upstream runtime that is actually loaded in this process. */
data class RuntimeInfo(
    val artifact: ArtifactInfo,
    val hostClass: String,
    val hostMethodCount: Int,
    val capabilities: Capabilities,
)

/** The upstream artifact that was loaded (APK published by the upstream repository). */
data class ArtifactInfo(
    val tag: String,
    val source: String,
    val sha256: String?,
    val sizeBytes: Long,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
)

/**
 * Capabilities discovered by reflecting over the loaded upstream class.
 *
 * The SDK never assumes an upstream method exists: absent methods surface as missing capabilities
 * instead of failing deep inside a playback flow.
 */
data class Capabilities(
    val aniyomi: Boolean,
    val aniyomiFilters: Boolean,
    val aniyomiPreferences: Boolean,
    val aniyomiImageBytes: Boolean,
    val aniyomiHttpServerControl: Boolean,
    val aniyomiStreaming: Boolean,
    val cloudStream: Boolean,
    val cloudStreamStreaming: Boolean,
    val kotatsu: Boolean,
    val cancellation: Boolean,
    val shutdown: Boolean,
) {
    companion object {
        val NONE = Capabilities(
            aniyomi = false,
            aniyomiFilters = false,
            aniyomiPreferences = false,
            aniyomiImageBytes = false,
            aniyomiHttpServerControl = false,
            aniyomiStreaming = false,
            cloudStream = false,
            cloudStreamStreaming = false,
            kotatsu = false,
            cancellation = false,
            shutdown = false,
        )
    }
}
