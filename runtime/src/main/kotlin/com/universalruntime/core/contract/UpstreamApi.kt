package com.universalruntime.core.contract

/**
 * The exact upstream entry points this SDK depends on.
 *
 * This is *not* a copy of the upstream runtime: it is the list of calls the adapter makes and the
 * `upstream-sync` tool verifies against every new upstream release. If upstream removes or changes
 * one of these, sync reports a breaking change before the SDK ships it.
 *
 * `parameterCount` matches the JVM signature produced by the upstream Kotlin `@JvmOverloads`
 * annotations. The adapter resolves `name + parameterCount` on the loaded class.
 */
data class RequiredUpstreamCall(
    val method: String,
    val parameterCount: Int,
    val required: Boolean,
    val purpose: String,
)

object UpstreamApi {

    const val HOST_CLASS = "com.anymex.runtimehost.RuntimeBridge"
    const val LOGGER_CLASS = "com.anymex.runtimehost.Logger"

    /** Entry point used to load the runtime (kept in sync with the upstream loader). */
    const val HOST_ARTIFACT_ASSET = "anymex_runtime_host.apk"

    val requiredCalls: List<RequiredUpstreamCall> = listOf(
        RequiredUpstreamCall("initialize", 2, true, "Runtime/Injekt/DataStore initialisation"),
        RequiredUpstreamCall("shutdown", 0, false, "Clean shutdown of the runtime host"),
        RequiredUpstreamCall("cancelRequest", 1, false, "Cancellation of an in-flight upstream request"),

        RequiredUpstreamCall("getInstalledAnimeExtensions", 2, true, "Anime extension discovery"),
        RequiredUpstreamCall("getInstalledMangaExtensions", 2, true, "Manga/novel extension discovery"),

        RequiredUpstreamCall("aniyomiGetPopular", 5, false, "Anime/manga popular listing"),
        RequiredUpstreamCall("aniyomiGetLatestUpdates", 5, false, "Anime/manga latest listing"),
        RequiredUpstreamCall("aniyomiSearch", 7, true, "Anime/manga search"),
        RequiredUpstreamCall("aniyomiGetDetail", 5, true, "Detail + episode/chapter list"),
        RequiredUpstreamCall("aniyomiGetVideoList", 5, true, "Video source extraction"),
        RequiredUpstreamCall("aniyomiGetPageList", 5, true, "Manga page list"),
        RequiredUpstreamCall("aniyomiGetFilterList", 3, false, "Search filter descriptors"),
        RequiredUpstreamCall("aniyomiGetPreference", 3, false, "Extension preferences"),
        RequiredUpstreamCall("aniyomiSavePreference", 5, false, "Extension preference writes"),
        RequiredUpstreamCall("aniyomiGetImageBytes", 4, false, "Authenticated image fetch"),
        RequiredUpstreamCall("aniyomiStopHttpServer", 3, false, "Stop an extension's local HTTP server"),

        RequiredUpstreamCall("csGetRegisteredProviders", 0, false, "CloudStream provider registry"),
        RequiredUpstreamCall("csLoadPlugin", 2, false, "CloudStream plugin loading"),
        RequiredUpstreamCall("csUnloadPlugin", 1, false, "CloudStream plugin unloading"),
        RequiredUpstreamCall("csSearch", 5, false, "CloudStream search"),
        RequiredUpstreamCall("csGetDetail", 4, false, "CloudStream detail"),
        RequiredUpstreamCall("csGetVideoList", 4, false, "CloudStream link extraction"),
        RequiredUpstreamCall("csGetVideoListStream", 5, false, "CloudStream incremental link extraction"),

        RequiredUpstreamCall("kotatsuLoadExtensions", 2, false, "Kotatsu extension discovery"),
        RequiredUpstreamCall("kotatsuGetPopular", 3, false, "Kotatsu popular listing"),
        RequiredUpstreamCall("kotatsuGetLatestUpdates", 3, false, "Kotatsu latest listing"),
        RequiredUpstreamCall("kotatsuSearch", 4, false, "Kotatsu search"),
        RequiredUpstreamCall("kotatsuGetDetail", 5, false, "Kotatsu detail + chapters"),
        RequiredUpstreamCall("kotatsuGetPageList", 4, false, "Kotatsu page list"),
    )

    /**
     * Calls the SDK can expose but that are absent from every upstream release we have inspected.
     * They are probed at connect time and only surfaced when upstream adds them.
     */
    val optionalCalls: List<RequiredUpstreamCall> = listOf(
        RequiredUpstreamCall("aniyomiGetVideoListStream", 5, false, "Incremental Aniyomi episode extraction"),
    )
}
