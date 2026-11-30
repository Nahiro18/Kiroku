package com.universalruntime.adapter

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.universalruntime.core.error.RuntimeFailure
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Resolves the upstream bridge APK, verifies its SHA-256 pin, and keeps previously verified versions
 * around so the SDK can roll back to a known-good artifact.
 *
 * This is the only network access the adapter performs, and it happens once per artifact version.
 * Extension traffic and video bytes never flow through here.
 */
class UpstreamArtifactStore(
    private val context: Context,
    private val pinned: UpstreamArtifact,
    private val maxRetainedVersions: Int = 2,
) {

    private val root: File = File(context.filesDir, "upstream").apply { mkdirs() }

    fun resolve(
        policy: ArtifactPolicy,
        localFile: File? = null,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null,
    ): ResolvedArtifact {
        return when (policy) {
            ArtifactPolicy.LOCAL_FILE -> {
                val file = localFile
                    ?: throw RuntimeFailure.ArtifactUnavailable("ArtifactPolicy.LOCAL_FILE requires a file")
                if (!file.exists()) {
                    throw RuntimeFailure.ArtifactUnavailable("Local artifact not found: ${file.absolutePath}")
                }
                buildResolved(file, tag = "local:${file.name}", sha = sha256(file), origin = ArtifactOrigin.LOCAL_FILE)
            }

            ArtifactPolicy.BUNDLED_ONLY -> {
                val file = copyBundledAsset()
                    ?: throw RuntimeFailure.ArtifactUnavailable(
                        "No bundled upstream runtime found at assets/${pinned.assetName}. " +
                            "Run `./gradlew :upstream-sync:fetchArtifact` or use ArtifactPolicy.PINNED_DOWNLOAD.",
                    )
                verifyOrThrow(file)
                buildResolved(file, pinned.tag, sha256(file), ArtifactOrigin.BUNDLED_ASSET)
            }

            ArtifactPolicy.PINNED_DOWNLOAD -> {
                val cached = cachedVersion(pinned.tag)
                if (cached != null) {
                    verifyOrThrow(cached)
                    return buildResolved(cached, pinned.tag, sha256(cached), ArtifactOrigin.CACHED_DOWNLOAD)
                }
                val downloaded = download(onProgress)
                buildResolved(downloaded, pinned.tag, sha256(downloaded), ArtifactOrigin.DOWNLOADED)
            }

            ArtifactPolicy.AUTO -> {
                copyBundledAsset()?.let { file ->
                    verifyOrThrow(file)
                    return buildResolved(file, pinned.tag, sha256(file), ArtifactOrigin.BUNDLED_ASSET)
                }
                cachedVersion(pinned.tag)?.let { file ->
                    if (verify(file)) {
                        return buildResolved(file, pinned.tag, sha256(file), ArtifactOrigin.CACHED_DOWNLOAD)
                    }
                    Log.w(TAG, "Cached artifact failed pin verification, deleting: ${file.absolutePath}")
                    file.parentFile?.deleteRecursively()
                }
                val downloaded = download(onProgress)
                buildResolved(downloaded, pinned.tag, sha256(downloaded), ArtifactOrigin.DOWNLOADED)
            }
        }
    }

    /**
     * Returns the most recent artifact other than [excludeTag] that still matches the SHA-256 recorded
     * next to it when it was downloaded/copied. Older versions are retained for exactly this purpose.
     */
    fun rollbackCandidate(excludeTag: String): ResolvedArtifact? {
        val versions = root.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        for (dir in versions) {
            if (dir.name == excludeTag) continue
            val apk = dir.listFiles()?.firstOrNull { it.name.endsWith(".apk") } ?: continue
            val expected = File(dir, SHA_SIDECAR).takeIf { it.exists() }?.readText()?.trim()
            val actual = sha256(apk)
            val ok = when {
                expected.isNullOrBlank() -> pinned.isPinned && actual.equals(pinned.sha256, true)
                else -> actual.equals(expected, true)
            }
            if (ok) {
                return buildResolved(apk, dir.name, actual, ArtifactOrigin.ROLLBACK)
            }
        }
        return null
    }

    fun cachedVersion(tag: String): File? {
        val dir = File(root, tag)
        val apk = dir.listFiles()?.firstOrNull { it.name.endsWith(".apk") } ?: return null
        return apk.takeIf { it.exists() && it.length() > 0 }
    }

    fun verify(file: File, expectedSha256: String = pinned.sha256): Boolean {
        if (!pinned.isPinned) return false
        if (!file.exists()) return false
        return sha256(file).equals(expectedSha256, ignoreCase = true)
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun verifyOrThrow(file: File) {
        if (!pinned.isPinned) {
            throw RuntimeFailure.ArtifactUnavailable(
                "No upstream artifact pin is configured (tag='${pinned.tag}'). " +
                    "Run ./gradlew :upstream-sync:syncUpstream to generate one.",
            )
        }
        val actual = sha256(file)
        if (!actual.equals(pinned.sha256, ignoreCase = true)) {
            throw RuntimeFailure.ArtifactVerificationFailed(
                "Upstream artifact SHA-256 mismatch for ${file.name}: expected ${pinned.sha256}, got $actual. " +
                    "Refusing to load unverified code.",
            )
        }
    }

    private fun copyBundledAsset(): File? {
        val assetName = pinned.assetName
        val destDir = File(root, pinned.tag)
        val dest = File(destDir, assetName)
        return try {
            val assets = context.assets.list("")?.toSet().orEmpty()
            if (assetName !in assets) return null
            destDir.mkdirs()
            val tmp = File(destDir, "$assetName.tmp")
            context.assets.open(assetName).use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            File(destDir, SHA_SIDECAR).writeText(sha256(dest))
            dest
        } catch (t: Throwable) {
            Log.w(TAG, "Could not copy bundled upstream asset: ${t.message}")
            null
        }
    }

    private fun download(onProgress: ((Long, Long) -> Unit)?): File {
        if (!pinned.isPinned) {
            throw RuntimeFailure.ArtifactUnavailable(
                "No upstream artifact pin is configured (tag='${pinned.tag}'). " +
                    "Run ./gradlew :upstream-sync:syncUpstream to generate one.",
            )
        }
        val destDir = File(root, pinned.tag).apply { mkdirs() }
        val dest = File(destDir, pinned.assetName)
        val tmp = File(destDir, "${pinned.assetName}.tmp")
        if (tmp.exists()) tmp.delete()

        Log.i(TAG, "Downloading upstream runtime ${pinned.tag} from ${pinned.downloadUrl}")
        val connection = openConnection(pinned.downloadUrl)
        try {
            val total = connection.contentLengthLong
            var downloaded = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        onProgress?.invoke(downloaded, total)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(pinned.sha256, ignoreCase = true)) {
                tmp.delete()
                throw RuntimeFailure.ArtifactVerificationFailed(
                    "Downloaded upstream artifact failed SHA-256 verification " +
                        "(expected ${pinned.sha256}, got $actual). The file was discarded.",
                )
            }
            if (pinned.sizeBytes > 0 && downloaded != pinned.sizeBytes) {
                Log.w(TAG, "Artifact size differs from pin ($downloaded != ${pinned.sizeBytes}); checksum matched, continuing.")
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            dest.setReadable(true, false)
            File(destDir, SHA_SIDECAR).writeText(pinned.sha256)
            pruneOldVersions(keep = pinned.tag)
            return dest
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        var current = URL(url)
        var redirects = 0
        while (redirects < 6) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "UniversalAnymeXRuntime/1.0 (+upstream artifact fetch)")
                setRequestProperty("Accept", "application/octet-stream")
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: break
                connection.disconnect()
                current = URL(current, location)
                redirects++
                continue
            }
            if (code != HttpURLConnection.HTTP_OK) {
                connection.disconnect()
                throw RuntimeFailure.ArtifactUnavailable(
                    "Upstream artifact download failed with HTTP $code for ${pinned.downloadUrl}",
                )
            }
            return connection
        }
        throw RuntimeFailure.ArtifactUnavailable("Too many redirects while downloading ${pinned.downloadUrl}")
    }

    private fun pruneOldVersions(keep: String) {
        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }.orEmpty()
        var retained = 0
        for (dir in dirs) {
            if (dir.name == keep) continue
            retained++
            if (retained >= maxRetainedVersions) dir.deleteRecursively()
        }
    }

    private fun buildResolved(file: File, tag: String, sha: String, origin: ArtifactOrigin): ResolvedArtifact {
        val info = packageInfo(file)
        return ResolvedArtifact(
            file = file,
            tag = tag,
            sha256 = sha,
            sizeBytes = file.length(),
            origin = origin,
            packageName = info?.packageName,
            versionName = info?.versionName,
            versionCode = info?.longVersionCode,
        )
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(file: File): android.content.pm.PackageInfo? = try {
        context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
    } catch (_: Throwable) {
        null
    }

    private companion object {
        const val TAG = "UpstreamArtifactStore"
        const val SHA_SIDECAR = ".sha256"
    }
}

/** Reads the APK's own version metadata without installing it. */
internal fun PackageManager.archivePackageInfo(path: String): android.content.pm.PackageInfo? =
    try {
        getPackageArchiveInfo(path, 0)
    } catch (_: Throwable) {
        null
    }
