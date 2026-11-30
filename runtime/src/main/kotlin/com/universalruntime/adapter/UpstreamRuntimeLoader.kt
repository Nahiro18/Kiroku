package com.universalruntime.adapter

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import dalvik.system.DexClassLoader
import java.io.File
import java.util.zip.ZipFile

/**
 * Loads the upstream `com.anymex.runtimehost.RuntimeBridge` object out of the bridge APK published by
 * RyanYuuki/AnymeXExtensionRuntimeBridge.
 *
 * This deliberately mirrors the loading strategy of the upstream Flutter plugin's `RuntimeLoader`:
 *
 *  * the APK is copied into app-private storage before loading,
 *  * matching ABI native libraries bundled in the APK are extracted next to it,
 *  * a child-first `DexClassLoader` is used so the APK's own dependencies win over the host app,
 *  * platform/framework classes are still resolved from the app/system class loader,
 *  * the dex optimisation directory is invalidated when the artifact changes.
 *
 * Keeping this behaviour identical is what allows the consuming Kotlin app to run the *unmodified*
 * upstream runtime: we load the same artifact the Flutter app loads, with the same class loader
 * rules. Nothing of the upstream runtime is reimplemented here.
 */
object UpstreamRuntimeLoader {

    private const val PLUGIN_DIR = "plugins"
    private const val OPT_DIR = "plugin_opt"
    private const val LIB_DIR = "plugin_libs"
    private const val SHA_MARKER = ".artifact-sha256"

    private class ChildFirstClassLoader(
        dexPath: String,
        optimizedDirectory: String?,
        private val librarySearchPath: String?,
        parent: ClassLoader,
    ) : DexClassLoader(dexPath, optimizedDirectory, librarySearchPath, parent) {

        private val systemClassLoader: ClassLoader? = getSystemClassLoader()

        private fun shouldDelegateToParent(name: String?): Boolean {
            if (name == null) return false
            return name.startsWith("android.") ||
                name.startsWith("androidx.") ||
                name.startsWith("java.") ||
                name.startsWith("javax.") ||
                name.startsWith("io.flutter.") ||
                name.startsWith("com.ryan.runtimebridge.")
        }

        override fun loadClass(name: String?, resolve: Boolean): Class<*> {
            var c = findLoadedClass(name)

            if (c == null && systemClassLoader != null) {
                try {
                    c = systemClassLoader.loadClass(name)
                } catch (_: ClassNotFoundException) {
                }
            }

            if (c == null && shouldDelegateToParent(name)) {
                try {
                    c = parent.loadClass(name)
                } catch (_: ClassNotFoundException) {
                }
            }

            if (c == null) {
                try {
                    c = findClass(name)
                } catch (_: ClassNotFoundException) {
                    c = super.loadClass(name, resolve)
                }
            }

            if (resolve) {
                resolveClass(c)
            }
            return c
        }

        override fun findLibrary(name: String?): String? {
            if (name != null && librarySearchPath != null) {
                val direct = File(librarySearchPath, "lib$name.so")
                if (direct.exists()) return direct.absolutePath
            }
            return super.findLibrary(name)
        }
    }

    data class LoadedUpstream(
        val classLoader: ClassLoader,
        val bridgeClass: Class<*>,
        val bridgeInstance: Any,
        val loadedApk: File,
    )

    @SuppressLint("SetWorldReadable")
    fun load(
        context: Context,
        apkFile: File,
        artifactSha256: String,
        hostClassName: String,
    ): LoadedUpstream {
        require(apkFile.exists()) { "Upstream artifact not found at ${apkFile.absolutePath}" }

        val privateDir = File(context.filesDir, PLUGIN_DIR).apply { mkdirs() }
        val target = File(privateDir, apkFile.name)
        val shaMarker = File(privateDir, SHA_MARKER)

        val currentSha = shaMarker.takeIf { it.exists() }?.readText()
        val artifactChanged = currentSha != artifactSha256 ||
            !target.exists() ||
            target.length() != apkFile.length()

        if (artifactChanged) {
            val tmp = File(privateDir, "${apkFile.name}.tmp")
            apkFile.inputStream().use { input -> tmp.outputStream().use(input::copyTo) }
            tmp.setLastModified(apkFile.lastModified())
            if (target.exists()) {
                target.setWritable(true, false)
                target.delete()
            }
            if (!tmp.renameTo(target)) {
                tmp.inputStream().use { input -> target.outputStream().use(input::copyTo) }
                tmp.delete()
            }
            shaMarker.writeText(artifactSha256)
            clearOptimizedDirectory(context)
        }

        target.setReadable(true, false)
        target.setWritable(false, false)

        val optimizedDir = File(context.codeCacheDir, OPT_DIR).apply { mkdirs() }
        val nativeDir = extractNativeLibraries(context, target)

        val loader = ChildFirstClassLoader(
            target.absolutePath,
            optimizedDir.absolutePath,
            nativeDir?.absolutePath,
            context.classLoader,
        )

        val cls = loader.loadClass(hostClassName)
        val instance = try {
            cls.getField("INSTANCE").get(null)
        } catch (_: Exception) {
            cls.getDeclaredConstructor().newInstance()
        }
        return LoadedUpstream(loader, cls, instance, target)
    }

    fun clearWholeCache(context: Context) {
        File(context.codeCacheDir, OPT_DIR).deleteRecursively()
        File(context.codeCacheDir, LIB_DIR).deleteRecursively()
        File(context.filesDir, PLUGIN_DIR).deleteRecursively()
    }

    private fun clearOptimizedDirectory(context: Context) {
        val optimizedDir = File(context.codeCacheDir, OPT_DIR)
        if (optimizedDir.exists()) optimizedDir.deleteRecursively()
        optimizedDir.mkdirs()
    }

    private fun extractNativeLibraries(context: Context, apkFile: File): File? {
        val abiList = Build.SUPPORTED_ABIS
        val outDir = File(context.codeCacheDir, LIB_DIR).apply { mkdirs() }

        ZipFile(apkFile).use { zip ->
            var matchedAbi: String? = null
            for (abi in abiList) {
                val prefix = "lib/$abi/"
                val hasMatch = zip.entries().asSequence().any {
                    it.name.startsWith(prefix) && it.name.endsWith(".so")
                }
                if (hasMatch) {
                    matchedAbi = abi
                    break
                }
            }
            if (matchedAbi == null) return null

            val prefix = "lib/$matchedAbi/"
            zip.entries().asSequence()
                .filter { it.name.startsWith(prefix) && it.name.endsWith(".so") }
                .forEach { entry ->
                    val libName = entry.name.substringAfterLast('/')
                    val out = File(outDir, libName)
                    if (!out.exists() || out.length() != entry.size) {
                        if (out.exists()) {
                            out.setWritable(true, false)
                            out.delete()
                        }
                        zip.getInputStream(entry).use { input -> out.outputStream().use(input::copyTo) }
                        out.setReadable(true, false)
                        out.setExecutable(true, false)
                        out.setWritable(false, false)
                    }
                }
        }
        return outDir
    }
}
