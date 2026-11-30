package com.universalruntime.adapter

import com.universalruntime.core.contract.UpstreamApi

/**
 * An immutable description of an upstream bridge artifact (the APK published by
 * RyanYuuki/AnymeXExtensionRuntimeBridge).
 *
 * [sha256] is the integrity pin: the adapter refuses to load bytes that do not match it.
 */
data class UpstreamArtifact(
    val tag: String,
    val assetName: String = UpstreamApi.HOST_ARTIFACT_ASSET,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long = 0L,
) {
    val isPinned: Boolean get() = sha256.length == 64 && tag.isNotBlank() && tag != "unresolved"
}

/** Where the adapter should obtain the upstream artifact from. */
enum class ArtifactPolicy {
    /** Bundled asset if present, then a previously verified download, then a pinned download. */
    AUTO,

    /** Only use the APK packaged in the consuming app (assets/anymex_runtime_host.apk). */
    BUNDLED_ONLY,

    /** Only use a previously verified cached download, otherwise download the pinned release. */
    PINNED_DOWNLOAD,

    /** Load a caller-provided APK file (for local development / debugging). */
    LOCAL_FILE,
}

data class ResolvedArtifact(
    val file: java.io.File,
    val tag: String,
    val sha256: String,
    val sizeBytes: Long,
    val origin: ArtifactOrigin,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
)

enum class ArtifactOrigin {
    BUNDLED_ASSET,
    CACHED_DOWNLOAD,
    DOWNLOADED,
    LOCAL_FILE,
    ROLLBACK,
}
