package com.universalruntime.sdk

import com.universalruntime.core.convert.UpstreamConvert
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.CloudStreamProvider
import com.universalruntime.core.model.Episode
import com.universalruntime.core.model.MediaDetails
import com.universalruntime.core.model.MediaItem
import com.universalruntime.core.model.PagedResult
import com.universalruntime.core.model.VideoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * CloudStream plugin support.
 *
 * Plugin loading, search, detail resolution and extractor execution are performed by the upstream
 * runtime (which bundles CloudStream's extractor set). The SDK only translates calls and results.
 */
class CloudStreamApi internal constructor(private val runtime: UniversalExtensionRuntime) {

    private val context get() = runtime.appContext
    private val engine get() = runtime.engine

    /** Providers registered by plugins loaded in this process. */
    suspend fun providers(): List<CloudStreamProvider> {
        requireCloudStream("provider registry")
        return engine.execute("csGetRegisteredProviders", 0, { arrayOf<Any?>() }) {
            UpstreamConvert.cloudStreamProviders(it)
        }
    }

    /** Loads a CloudStream plugin APK/JAR through the upstream plugin manager. */
    suspend fun loadPlugin(pluginFile: File): Boolean {
        requireCloudStream("plugin loading")
        if (!pluginFile.isFile) {
            throw RuntimeFailure.InvalidArgument("Plugin not found: ${pluginFile.absolutePath}")
        }
        return engine.execute(
            "csLoadPlugin",
            2,
            { arrayOf(context, pluginFile.absolutePath) },
        ) { it as? Boolean ?: false }
    }

    /** Unloads a previously loaded provider/plugin. */
    suspend fun unloadPlugin(apiNameOrInternalName: String): Boolean {
        requireCloudStream("plugin unloading")
        return engine.execute(
            "csUnloadPlugin",
            1,
            { arrayOf(apiNameOrInternalName) },
        ) { it as? Boolean ?: false }
    }

    /**
     * @param apiName provider name; `null` searches every registered provider.
     */
    suspend fun search(query: String, apiName: String? = null, page: Int = 1): PagedResult<MediaItem> {
        requireCloudStream("search")
        return engine.execute(
            "csSearch",
            5,
            { scope -> arrayOf(context, query, apiName, page, scope.parameters) },
        ) { UpstreamConvert.pagedMedia(it) }
    }

    suspend fun details(apiName: String, media: MediaItem): MediaDetails {
        requireCloudStream("details")
        val payload = engine.execute(
            "csGetDetail",
            4,
            { scope -> arrayOf(context, apiName, media.url, scope.parameters) },
        ) { it }
        return UpstreamConvert.mediaDetails(payload)
            ?: throw RuntimeFailure.UpstreamCallFailed(
                "csGetDetail",
                "the upstream provider returned no detail for ${media.url}",
            )
    }

    /** Full link extraction for one episode. */
    suspend fun videoList(apiName: String, episode: Episode): List<VideoSource> =
        videoList(apiName, episode.url)

    suspend fun videoList(apiName: String, dataUrl: String): List<VideoSource> {
        requireCloudStream("link extraction")
        return engine.execute(
            "csGetVideoList",
            4,
            { scope -> arrayOf(context, apiName, dataUrl, scope.parameters) },
        ) { UpstreamConvert.videos(it) }
    }

    /**
     * Incremental extraction: each link is emitted upstream as soon as its extractor resolves.
     *
     * This is the upstream `csGetVideoListStream` behaviour; the SDK does not buffer, re-order or
     * re-resolve links, and closing the flow cancels the upstream extraction.
     */
    fun videoStream(apiName: String, episode: Episode): Flow<VideoSource> = videoStream(apiName, episode.url)

    fun videoStream(apiName: String, dataUrl: String): Flow<VideoSource> = callbackFlow {
        runtime.requireCapability(
            engine.capabilities.cloudStreamStreaming,
            "incremental CloudStream extraction (csGetVideoListStream)",
            "Use ::videoList on this upstream version.",
        )
        val token = engine.newRequestToken()
        val job = launch(Dispatchers.IO) {
            try {
                engine.stream(
                    token = token,
                    method = "csGetVideoListStream",
                    parameterCount = 5,
                    buildArgs = { scope, callback ->
                        arrayOf(context, apiName, dataUrl, callback, scope.parameters)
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

    private fun requireCloudStream(operation: String) {
        runtime.requireCapability(
            engine.capabilities.cloudStream,
            "CloudStream $operation",
            "Load a CloudStream plugin first, or connect an upstream runtime that exposes the CloudStream bridge.",
        )
    }
}
