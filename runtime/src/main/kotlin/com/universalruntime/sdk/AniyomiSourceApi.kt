package com.universalruntime.sdk

import com.universalruntime.core.convert.UpstreamConvert
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.Episode
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.ExtensionPreference
import com.universalruntime.core.model.FilterDescriptor
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PageSource
import com.universalruntime.core.model.PagedResult
import com.universalruntime.core.model.VideoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/**
 * Shared implementation for Aniyomi/Kotatsu-style sources (anime and manga differ only by the
 * `isAnime` flag the upstream host expects).
 *
 * Every call maps 1:1 onto an upstream `RuntimeBridge` method; no paging, caching or retry logic is
 * added here.
 */
open class AniyomiSourceApi internal constructor(
    protected val runtime: UniversalExtensionRuntime,
    private val isAnime: Boolean,
) {

    protected val context get() = runtime.appContext
    internal val engine get() = runtime.engine

    suspend fun popular(source: ExtensionInfo, page: Int = 1): PagedResult<MediaItem> {
        requireAniyomi("popular listing")
        return engine.execute(
            "aniyomiGetPopular",
            5,
            { scope -> arrayOf(context, source.sourceId, isAnime, page, scope.parameters) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun latest(source: ExtensionInfo, page: Int = 1): PagedResult<MediaItem> {
        requireAniyomi("latest updates")
        return engine.execute(
            "aniyomiGetLatestUpdates",
            5,
            { scope -> arrayOf(context, source.sourceId, isAnime, page, scope.parameters) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    /**
     * @param filters filter states previously obtained from [filters] (pass back the raw maps).
     */
    suspend fun search(
        source: ExtensionInfo,
        query: String,
        page: Int = 1,
        filters: List<Any?>? = null,
    ): PagedResult<MediaItem> {
        requireAniyomi("search")
        return engine.execute(
            "aniyomiSearch",
            7,
            { scope ->
                arrayOf(context, source.sourceId, isAnime, query, page, filters, scope.parameters)
            },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun details(source: ExtensionInfo, media: MediaItem): MediaDetails {
        requireAniyomi("details")
        val payload = engine.execute(
            "aniyomiGetDetail",
            5,
            { scope -> arrayOf(context, source.sourceId, isAnime, media.toUpstreamMap(), scope.parameters) },
        ) { it }
        val details = UpstreamConvert.mediaDetails(payload)
            ?: throw RuntimeFailure.UpstreamCallFailed(
                "aniyomiGetDetail",
                "the upstream source returned no detail for ${media.url}",
            )
        if (details.episodes.isEmpty()) {
            // A source that resolves the show but returns no episodes leaves the host app with an
            // empty list and nothing to explain it, so name the source and the item in the log.
            engine.log("aniyomiGetDetail returned no episodes for '${source.name}' (${media.url})")
        }
        return details
    }

    /** Episode list for anime sources / chapter list for manga sources. */
    suspend fun episodes(source: ExtensionInfo, media: MediaItem): List<Episode> =
        details(source, media).episodes

    suspend fun pageList(source: ExtensionInfo, chapter: Episode): List<PageSource> {
        if (isAnime) {
            throw RuntimeFailure.UnsupportedCapability(
                "pageList is only available for manga sources; use videoList for anime sources.",
            )
        }
        requireAniyomi("manga page list")
        return engine.execute(
            "aniyomiGetPageList",
            5,
            { scope ->
                arrayOf(context, source.sourceId, isAnime, chapter.toUpstreamChapterMap(), scope.parameters)
            },
        ) { UpstreamConvert.pages(it) }
    }

    /** Filter descriptors for this source, when the upstream source exposes them. */
    suspend fun filters(source: ExtensionInfo): List<FilterDescriptor> {
        runtime.requireCapability(
            engine.capabilities.aniyomiFilters,
            "search filters",
            "Use the source without filters, or update the upstream pin.",
        )
        return engine.execute(
            "aniyomiGetFilterList",
            3,
            { arrayOf(context, source.sourceId, isAnime) },
        ) { UpstreamConvert.filters(it) }
    }

    suspend fun preferences(source: ExtensionInfo): List<ExtensionPreference> {
        runtime.requireCapability(
            engine.capabilities.aniyomiPreferences,
            "extension preferences",
            "This upstream artifact does not expose aniyomiGetPreference/aniyomiSavePreference.",
        )
        return engine.execute(
            "aniyomiGetPreference",
            3,
            { arrayOf(context, source.sourceId, isAnime) },
        ) { UpstreamConvert.preferences(it) }
    }

    /**
     * @param action `"change"` (default) or `"click"`; matches upstream's preference handler dispatch.
     */
    suspend fun savePreference(
        source: ExtensionInfo,
        key: String,
        value: Any?,
        action: String = "change",
    ): Boolean {
        runtime.requireCapability(
            engine.capabilities.aniyomiPreferences,
            "extension preferences",
            "This upstream artifact does not expose aniyomiSavePreference.",
        )
        return engine.execute(
            "aniyomiSavePreference",
            5,
            { arrayOf(context, source.sourceId, key, action, value) },
        ) { it as? Boolean ?: false }
    }

    /** Fetches image bytes through the extension's own client (cookies, headers, Cloudflare). */
    suspend fun imageBytes(source: ExtensionInfo, url: String): ByteArray? {
        runtime.requireCapability(
            engine.capabilities.aniyomiImageBytes,
            "authenticated image fetching",
            "This upstream artifact does not expose aniyomiGetImageBytes.",
        )
        return engine.execute(
            "aniyomiGetImageBytes",
            4,
            { arrayOf(context, source.sourceId, isAnime, url) },
        ) { it as? ByteArray }
    }

    /** Stops an extension's local HTTP server, when it started one. */
    suspend fun stopHttpServer(source: ExtensionInfo): Boolean {
        runtime.requireCapability(
            engine.capabilities.aniyomiHttpServerControl,
            "HTTP server control",
            "This upstream artifact does not expose aniyomiStopHttpServer.",
        )
        return engine.execute(
            "aniyomiStopHttpServer",
            3,
            { arrayOf(context, source.sourceId, isAnime) },
        ) { it as? Boolean ?: false }
    }

    protected fun requireAniyomi(operation: String) {
        runtime.requireCapability(
            engine.capabilities.aniyomi,
            operation,
            "Connect an upstream runtime that exposes the Aniyomi/Tachiyomi bridge calls.",
        )
    }
}

/** Anime sources. */
class AnimeApi internal constructor(runtime: UniversalExtensionRuntime) :
    AniyomiSourceApi(runtime, isAnime = true) {

    /** Extracted video sources for one episode. URLs and headers are returned unmodified. */
    suspend fun videoList(source: ExtensionInfo, episode: Episode): List<VideoSource> {
        requireAniyomi("video source extraction")
        return engine.execute(
            "aniyomiGetVideoList",
            5,
            { scope ->
                arrayOf(context, source.sourceId, true, episode.toUpstreamEpisodeMap(), scope.parameters)
            },
        ) { UpstreamConvert.videos(it) }
    }

    /**
     * Incremental extraction for one episode, when the upstream runtime provides
     * `aniyomiGetVideoListStream`.
     *
     * Availability is probed at connect time, never assumed: released upstream APKs (v2.7.7
     * included) define both overloads, while upstream's current sources dropped it. When the
     * connected artifact lacks the call this throws [RuntimeFailure.UnsupportedCapability]
     * instead of pretending; use [videoList] then.
     */
    fun videoStream(source: ExtensionInfo, episode: Episode): Flow<VideoSource> =
        callbackFlow {
            runtime.requireCapability(
                engine.capabilities.aniyomiStreaming,
                "incremental Aniyomi extraction (aniyomiGetVideoListStream)",
                "Use ::videoList on this upstream version; streaming extraction is only used when upstream adds the call.",
            )
            val token = engine.newRequestToken()
            val job = launch(Dispatchers.IO) {
                try {
                    engine.stream(
                        token = token,
                        method = "aniyomiGetVideoListStream",
                        parameterCount = 5,
                        buildArgs = { scope, callback ->
                            arrayOf(
                                context,
                                source.sourceId,
                                episode.toUpstreamEpisodeMap(),
                                callback,
                                scope.parameters,
                            )
                        },
                        onLink = { map -> trySend(UpstreamConvert.videoSource(map)) },
                    )
                    close()
                } catch (t: Throwable) {
                    close(t)
                }
            }
            awaitClose {
                job.cancel()
                engine.cancelRequest(token)
            }
        }
}

/** Manga sources (also used for novel extensions exposed through the manga endpoint). */
class MangaApi internal constructor(runtime: UniversalExtensionRuntime) :
    AniyomiSourceApi(runtime, isAnime = false)

internal fun MediaItem.toUpstreamMap(): Map<String, Any?> = raw ?: mapOf(
    "url" to url,
    "title" to title,
    "thumbnail_url" to cover,
    "description" to description,
    "artist" to artist,
    "author" to author,
    // Upstream's SAnime.create().apply { genre = ... } expects a single string.
    "genre" to genres.joinToString(", ").ifBlank { null },
)

internal fun Episode.toUpstreamChapterMap(): Map<String, Any?> = raw ?: mapOf(
    "name" to name,
    "url" to url,
    "episode_number" to (number ?: 0f),
    "scanlator" to scanlator,
)
