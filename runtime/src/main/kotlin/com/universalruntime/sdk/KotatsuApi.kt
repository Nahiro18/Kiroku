package com.universalruntime.sdk

import com.universalruntime.core.convert.UpstreamConvert
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PageSource
import com.universalruntime.core.model.PagedResult

/**
 * Kotatsu manga source support (`kotatsu-parsers` plugins loaded by the upstream host).
 */
class KotatsuApi internal constructor(private val runtime: UniversalExtensionRuntime) {

    private val context get() = runtime.appContext
    private val engine get() = runtime.engine

    /** Scans [folderPath] (default: app `filesDir`, i.e. upstream's default) for Kotatsu plugins. */
    suspend fun loadExtensions(folderPath: String? = runtime.config.kotatsuExtensionsRoot?.absolutePath): List<ExtensionInfo> {
        requireKotatsu("extension loading")
        return engine.execute(
            "kotatsuLoadExtensions",
            2,
            { arrayOf(context, folderPath) },
        ) { UpstreamConvert.extensionList(it) }
    }

    suspend fun popular(sourceId: String, page: Int = 1): PagedResult<MediaItem> {
        requireKotatsu("popular listing")
        return engine.execute(
            "kotatsuGetPopular",
            3,
            { arrayOf(context, sourceId, page) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun latest(sourceId: String, page: Int = 1): PagedResult<MediaItem> {
        requireKotatsu("latest updates")
        return engine.execute(
            "kotatsuGetLatestUpdates",
            3,
            { arrayOf(context, sourceId, page) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun search(sourceId: String, query: String, page: Int = 1): PagedResult<MediaItem> {
        requireKotatsu("search")
        return engine.execute(
            "kotatsuSearch",
            4,
            { arrayOf(context, sourceId, query, page) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun details(sourceId: String, media: MediaItem): MediaDetails {
        requireKotatsu("details")
        val payload = engine.execute(
            "kotatsuGetDetail",
            5,
            {
                arrayOf(
                    context,
                    sourceId,
                    media.url,
                    media.title,
                    media.cover.orEmpty(),
                )
            },
        ) { it }
        return UpstreamConvert.mediaDetails(payload)
            ?: throw RuntimeFailure.UpstreamCallFailed(
                "kotatsuGetDetail",
                "the upstream parser returned no detail for ${media.url}",
            )
    }

    suspend fun pageList(sourceId: String, chapterUrl: String, chapterName: String): List<PageSource> {
        requireKotatsu("page list")
        return engine.execute(
            "kotatsuGetPageList",
            4,
            { arrayOf(context, sourceId, chapterUrl, chapterName) },
        ) { UpstreamConvert.pages(it) }
    }

    private fun requireKotatsu(operation: String) {
        runtime.requireCapability(
            engine.capabilities.kotatsu,
            "Kotatsu $operation",
            "Add a Kotatsu plugin, or connect an upstream runtime that exposes the Kotatsu bridge.",
        )
    }
}
