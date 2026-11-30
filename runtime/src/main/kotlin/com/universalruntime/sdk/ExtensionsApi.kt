package com.universalruntime.sdk

import android.content.Context
import com.universalruntime.core.convert.UpstreamConvert
import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.ExtensionKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Extension discovery and management.
 *
 * Discovery is performed by the upstream host (`getInstalledAnimeExtensions` /
 * `getInstalledMangaExtensions`). The SDK adds no scanning or parsing of its own.
 */
class ExtensionsApi internal constructor(private val runtime: UniversalExtensionRuntime) {

    private val engine get() = runtime.engine
    private val context: Context get() = runtime.appContext

    private val _cache = MutableStateFlow<List<ExtensionInfo>>(emptyList())

    /** Last successfully listed set of sources (empty until [refresh] or [installed] runs). */
    val cache: StateFlow<List<ExtensionInfo>> = _cache.asStateFlow()

    /** Installed sources of one family. Manga and novel extensions are served by the manga endpoint. */
    suspend fun installed(kind: ExtensionKind = ExtensionKind.ANIME): List<ExtensionInfo> {
        runtime.requireCapability(
            available = engine.capabilities.aniyomi,
            capability = "extension discovery",
            detail = "The loaded upstream artifact does not expose getInstalledAnime/MangaExtensions.",
        )
        val manga = kind != ExtensionKind.ANIME
        val method = if (manga) "getInstalledMangaExtensions" else "getInstalledAnimeExtensions"
        val path = runtime.config.externalExtensionsRoot?.absolutePath
        return engine.execute(method, 2, { arrayOf(context, path) }) { payload ->
            UpstreamConvert.extensionList(payload)
        }
    }

    /** Installed anime + manga (+ novel, via the manga endpoint) sources. */
    suspend fun installedAll(): List<ExtensionInfo> = installed(ExtensionKind.ANIME) + installed(ExtensionKind.MANGA)

    /**
     * Re-lists installed sources and updates [cache].
     * Call after installing/uninstalling or when the user adds extensions.
     */
    suspend fun refresh(): List<ExtensionInfo> {
        val all = installedAll()
        _cache.value = all
        return all
    }

    /** Local filter over the installed sources (no network call; the upstream host has no "remote search"). */
    suspend fun search(query: String, kind: ExtensionKind? = null): List<ExtensionInfo> {
        val pool = if (kind == null) refresh() else installed(kind).also { _cache.value = it }
        if (query.isBlank()) return pool
        val needle = query.trim().lowercase()
        return pool.filter { info ->
            info.name.lowercase().contains(needle) ||
                info.sourceId.lowercase().contains(needle) ||
                info.packageName?.lowercase()?.contains(needle) == true ||
                info.language.lowercase().contains(needle) ||
                info.baseUrl.lowercase().contains(needle)
        }
    }

    /** The installed source with [sourceId], or `null`. */
    suspend fun find(sourceId: String, kind: ExtensionKind? = null): ExtensionInfo? {
        val pool = if (kind == null) installedAll() else installed(kind)
        return pool.firstOrNull { it.sourceId == sourceId }
    }

    /**
     * Installs an extension APK the same way the upstream plugin does: the APK is copied into the
     * folder the upstream loader scans (`<root>/exts` for anime, `<root>/exts_manga` for manga/novel),
     * then the loader's own discovery is re-run.
     *
     * The upstream runtime host intentionally exposes no install endpoint (installation is a
     * file-placement step in the upstream plugin), so this is the adapter's only extension-file work.
     * Extension execution still happens exclusively inside the upstream runtime.
     *
     * @return the sources contributed by that package after re-scanning (may be empty if the APK
     * contains no loadable source).
     */
    suspend fun install(extensionApk: File, kind: ExtensionKind = ExtensionKind.ANIME): List<ExtensionInfo> =
        withContext(Dispatchers.IO) {
            if (!extensionApk.isFile) {
                throw RuntimeFailure.InvalidArgument("Extension APK not found: ${extensionApk.absolutePath}")
            }
            val packageName = runCatching {
                context.packageManager.getPackageArchiveInfo(extensionApk.absolutePath, 0)?.packageName
            }.getOrNull() ?: throw RuntimeFailure.InvalidArgument(
                "Not a readable Android APK (no package metadata): ${extensionApk.absolutePath}",
            )

            val dir = installDirectory(kind)
            dir.mkdirs()
            val target = File(dir, "$packageName.apk")
            val tmp = File(dir, "$packageName.apk.tmp")
            extensionApk.inputStream().use { input -> tmp.outputStream().use(input::copyTo) }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            runCatching { target.setReadOnly() }

            val all = installedAll()
            _cache.value = all
            all.filter { it.packageName == packageName }
        }

    /**
     * Removes an installed extension package from disk and re-runs upstream discovery.
     * Returns `true` when a file was removed.
     */
    suspend fun uninstall(packageName: String, kind: ExtensionKind = ExtensionKind.ANIME): Boolean =
        withContext(Dispatchers.IO) {
            if (packageName.isBlank()) {
                throw RuntimeFailure.InvalidArgument("packageName must not be blank")
            }
            val target = File(installDirectory(kind), "$packageName.apk")
            val removed = target.exists() && target.delete()
            File(context.cacheDir, "${packageName}_icon.png").delete()
            val all = installedAll()
            _cache.value = all
            removed
        }

    private fun installDirectory(kind: ExtensionKind): File {
        val root = runtime.config.extensionInstallRoot
            ?: runtime.config.externalExtensionsRoot
            ?: context.filesDir
        val dirName = if (kind == ExtensionKind.ANIME) "exts" else "exts_manga"
        return File(root, dirName)
    }
}
