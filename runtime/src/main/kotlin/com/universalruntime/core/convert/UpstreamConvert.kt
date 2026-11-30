package com.universalruntime.core.convert

import com.universalruntime.core.model.CloudStreamProvider
import com.universalruntime.core.model.Episode
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.ExtensionKind
import com.universalruntime.core.model.ExtensionPreference
import com.universalruntime.core.model.FilterDescriptor
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PageSource
import com.universalruntime.core.model.PagedResult
import com.universalruntime.core.model.PreferenceType
import com.universalruntime.core.model.Track
import com.universalruntime.core.model.VideoSource

/**
 * Converts the plain `Map`/`List` payloads produced by the upstream Android runtime host into the
 * typed models of this SDK.
 *
 * Design notes:
 *  * No JSON is involved. The host returns JVM collections; re-serialising them would add latency
 *    and could alter values (for example numeric precision or header casing).
 *  * Every field is read defensively because upstream evolves the payload keys over time.
 *  * Video URLs and headers are copied verbatim.
 */
object UpstreamConvert {

    // ------------------------------------------------------------------ helpers

    internal fun Any?.asString(): String? = when (this) {
        null -> null
        is String -> this
        else -> toString()
    }

    internal fun Any?.asNonBlankString(): String? = asString()?.takeIf { it.isNotBlank() && it != "null" }

    internal fun Any?.asBool(): Boolean = when (this) {
        is Boolean -> this
        is Number -> this.toInt() != 0
        is String -> this.equals("true", true) || this == "1"
        else -> false
    }

    internal fun Any?.asInt(): Int? = when (this) {
        is Number -> this.toInt()
        is String -> this.trim().toDoubleOrNull()?.toInt()
        else -> null
    }

    internal fun Any?.asFloat(): Float? = when (this) {
        is Number -> this.toFloat()
        is String -> this.trim().toFloatOrNull()
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    internal fun Any?.asMap(): Map<String, Any?>? = when (this) {
        is Map<*, *> -> this.entries
            .mapNotNull { (k, v) -> (k as? String)?.let { key -> key to v } }
            .toMap()
        else -> null
    }

    internal fun Any?.asMapList(): List<Map<String, Any?>> =
        (this as? List<*>)?.mapNotNull { it.asMap() } ?: emptyList()

    internal fun Any?.asStringList(): List<String> = when (this) {
        is List<*> -> this.mapNotNull { it.asString() }
        is Array<*> -> this.mapNotNull { it.asString() }
        is Set<*> -> this.mapNotNull { it.asString() }
        is String -> if (isBlank()) emptyList() else listOf(this)
        else -> emptyList()
    }

    internal fun Any?.asStringMap(): Map<String, String> = when (this) {
        is Map<*, *> -> this.entries
            .mapNotNull { (k, v) ->
                val key = (k as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val value = v.asString() ?: return@mapNotNull null
                key to value
            }
            .toMap()
        else -> emptyMap()
    }

    // ------------------------------------------------------------------ extensions

    fun extensionInfo(map: Map<String, Any?>): ExtensionInfo = ExtensionInfo(
        sourceId = map["id"].asString().orEmpty(),
        name = map["name"].asString().orEmpty(),
        kind = when (map["itemType"].asInt()) {
            1 -> ExtensionKind.ANIME
            0 -> ExtensionKind.MANGA
            else -> ExtensionKind.UNKNOWN
        },
        baseUrl = map["baseUrl"].asString().orEmpty(),
        language = map["lang"].asString().orEmpty(),
        isNsfw = map["isNsfw"].asBool(),
        iconUrl = map["iconUrl"].asNonBlankString(),
        version = map["version"].asNonBlankString(),
        packageName = map["pkgName"].asNonBlankString(),
        hasUpdate = map["hasUpdate"].asBool(),
        isObsolete = map["isObsolete"].asBool(),
        isShared = map["isShared"].asBool(),
        isPrivate = map["isPrivate"].asBool(),
        supportsLatest = map["supportsLatest"].asBool(),
        supportsPopular = map["supportsPopular"].asBool(),
    )

    fun extensionList(payload: Any?): List<ExtensionInfo> = payload.asMapList().map(::extensionInfo)

    /** CloudStream providers use a different key set (`url`/`language`/`plugin`) than Aniyomi sources. */
    fun cloudStreamProvider(map: Map<String, Any?>): CloudStreamProvider = CloudStreamProvider(
        apiName = (map["id"] ?: map["name"]).asString().orEmpty(),
        displayName = map["name"].asString().orEmpty(),
        mainUrl = map["url"].asString().orEmpty(),
        language = map["language"].asString().orEmpty(),
        pluginPath = map["plugin"].asString().orEmpty(),
        internalName = (map["internalName"] ?: map["name"]).asString().orEmpty(),
        iconUrl = map["iconUrl"].asNonBlankString(),
        hasSettings = map["hasSettings"].asBool(),
        raw = map,
    )

    fun cloudStreamProviders(payload: Any?): List<CloudStreamProvider> =
        payload.asMapList().map(::cloudStreamProvider)

    // ------------------------------------------------------------------ media

    fun mediaItem(map: Map<String, Any?>): MediaItem = MediaItem(
        url = map["url"].asString().orEmpty(),
        title = (map["title"] ?: map["name"]).asString().orEmpty(),
        cover = (map["cover"] ?: map["posterUrl"] ?: map["thumbnail_url"]).asNonBlankString(),
        description = map["description"].asNonBlankString(),
        artist = map["artist"].asNonBlankString(),
        author = map["author"].asNonBlankString(),
        genres = map["genre"].asStringList(),
        status = map["status"].asInt(),
        backgroundUrl = map["background_url"].asNonBlankString(),
        extra = map["extraData"].asMap().orEmpty(),
        raw = map,
    )

    fun mediaList(payload: Any?): List<MediaItem> = payload.asMapList().map(::mediaItem)

    /**
     * Accepts the upstream paged envelope `{ "list": [...], "hasNextPage": bool }`.
     * A bare list is also accepted (some upstream paths return only the list).
     */
    fun pagedMedia(payload: Any?): PagedResult<MediaItem> {
        val map = payload.asMap()
        if (map == null) {
            val list = mediaList(payload)
            return PagedResult(list, false)
        }
        return PagedResult(
            items = mediaList(map["list"] ?: map["items"]),
            hasNextPage = map["hasNextPage"].asBool(),
        )
    }

    fun mediaDetails(payload: Any?): MediaDetails? {
        val map = payload.asMap() ?: return null
        if (map.isEmpty()) return null
        return MediaDetails(
            title = (map["title"] ?: map["name"]).asString().orEmpty(),
            url = map["url"].asString().orEmpty(),
            cover = (map["cover"] ?: map["thumbnail_url"]).asNonBlankString(),
            artist = map["artist"].asNonBlankString(),
            author = map["author"].asNonBlankString(),
            description = map["description"].asNonBlankString(),
            genres = map["genre"].asStringList(),
            status = map["status"].asInt(),
            episodes = map["episodes"].asMapList().map(::episode),
            raw = map,
        )
    }

    fun episode(map: Map<String, Any?>): Episode {
        val rawNumber = map["episode_number"]
            ?: map["episodeNumber"]
            ?: map["chapter_number"]
        val number = rawNumber.asFloat()?.takeIf { it >= 0f }
        return Episode(
            url = map["url"].asString().orEmpty(),
            name = (map["name"] ?: map["title"]).asString().orEmpty(),
            number = number,
            season = map["season"].asInt(),
            dateUpload = map["date_upload"].asNonBlankString()
                ?: map["dateUpload"].asNonBlankString(),
            scanlator = map["scanlator"].asNonBlankString(),
            description = (map["description"] ?: map["memo"]).asNonBlankString(),
            raw = map,
        )
    }

    fun episodes(payload: Any?): List<Episode> = payload.asMapList().map(::episode)

    fun pages(payload: Any?): List<PageSource> =
        payload.asMapList().mapIndexed { index, map ->
            PageSource(
                url = map["url"].asString().orEmpty(),
                headers = map["headers"].asStringMap(),
                index = index,
            )
        }

    // ------------------------------------------------------------------ video

    /**
     * Converts one upstream video/link map.
     *
     * Headers are read from `headers` (Aniyomi) or from `extraData.allHeaders` (CloudStream, whose
     * link maps keep the raw extractor link under `extraData`). Nothing else is normalised: the URL
     * string and header values are preserved so playback requests match upstream exactly.
     */
    fun videoSource(map: Map<String, Any?>): VideoSource {
        val extraData = map["extraData"].asMap()
        val headers = map["headers"].asStringMap().ifEmpty {
            extraData?.get("allHeaders").asStringMap()
        }
        val rawTitle = map["title"].asNonBlankString()
        val rawQuality = map["quality"].asNonBlankString()
        return VideoSource(
            url = map["url"].asString().orEmpty(),
            title = rawTitle ?: rawQuality ?: "Default",
            quality = rawQuality ?: rawTitle ?: "Default",
            headers = headers,
            subtitles = (map["subtitles"]).asMapList().map(::track),
            audios = (map["audios"] ?: map["audioTracks"]).asMapList().map(::track),
            isM3u8 = map["isM3u8"].asBool() || map["url"].asString()?.contains(".m3u8", true) == true,
            isDash = map["isDash"].asBool() || map["type"].asInt() == 2,
            referer = map["referer"].asNonBlankString(),
            extractorData = map["extractorData"],
            qualityRank = map["qualityInt"].asInt() ?: map["resolution"].asInt(),
            source = map["source"].asNonBlankString(),
            extra = extraData.orEmpty(),
        )
    }

    private fun track(map: Map<String, Any?>): Track = Track(
        file = (map["file"] ?: map["url"]).asNonBlankString(),
        label = (map["label"] ?: map["lang"]).asNonBlankString(),
    )

    fun videos(payload: Any?): List<VideoSource> = payload.asMapList().map(::videoSource)

    // ------------------------------------------------------------------ misc

    fun preferences(payload: Any?): List<ExtensionPreference> = payload.asMapList().map { map ->
        ExtensionPreference(
            key = map["key"].asString().orEmpty(),
            title = map["title"].asNonBlankString(),
            summary = map["summary"].asNonBlankString(),
            type = PreferenceType.fromUpstream(map["type"].asString()),
            enabled = map["enabled"]?.asBool() ?: true,
            value = map["value"],
            entries = map["entries"].asStringList(),
            entryValues = map["entryValues"].asStringList(),
        )
    }

    fun filters(payload: Any?): List<FilterDescriptor> = payload.asMapList().map { map ->
        FilterDescriptor(
            name = map["name"].asString().orEmpty(),
            type = map["type"].asString().orEmpty(),
            state = map["state"],
            values = map["values"].asStringList(),
            raw = map,
        )
    }
}
