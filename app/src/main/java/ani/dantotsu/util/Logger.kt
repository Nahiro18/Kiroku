package ani.dantotsu.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import ani.dantotsu.App
import ani.dantotsu.BuildConfig
import ani.dantotsu.connections.crashlytics.CrashlyticsInterface
import ani.dantotsu.others.CrashActivity
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.snackString
import ani.dantotsu.util.Logger.getDeviceAndAppInfo
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Date
import java.util.concurrent.Executors
import kotlin.system.exitProcess

object Logger {
    var file: File? = null
    private var appContext: Context? = null
    private var logDir: File? = null
    private var fileDate = ""
    private var document: DocumentFile? = null
    private var documentDate = ""
    private val loggerExecutor = Executors.newSingleThreadExecutor()

    enum class Level { DEBUG, INFO, WARN, ERROR }

    private fun today(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(Date())

    private fun openDayFile(context: Context) {
        val day = today()
        logDir = context.getExternalFilesDir(null)
        val dir = logDir ?: return
        dir.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".txt") }
            ?.forEach {
                val age = (System.currentTimeMillis() - it.lastModified()) / 86400000
                if (age > 7) it.delete()
            }
        dir.resolve("log.txt").takeIf { it.exists() }?.delete()
        file = File(dir, "log-$day.txt")
        fileDate = day
        if (file?.exists() == true) {
            if (file!!.length() > 1024 * 1024 * 5) {
                file?.delete()
                file?.createNewFile()
            }
        } else {
            file?.createNewFile()
        }
    }

    private fun rolloverIfNeeded() {
        if (file != null && fileDate != today()) {
            fileDate = today()
            logDir?.let {
                file = File(it, "log-$fileDate.txt")
                file?.takeIf { f -> !f.exists() }?.createNewFile()
            }
        }
    }

    /** The folder the user picked in Settings, or null when the app's own folder is used. */
    fun logFolderUri(): Uri? = try {
        PrefManager.getVal<String>(PrefName.LogFolder)
            .takeIf { it.isNotBlank() }
            ?.let(Uri::parse)
    } catch (_: Exception) {
        null
    }

    /**
     * Writes the log to the folder the user picked, or back to the app's folder for null.
     *
     * Android only keeps a picked folder usable after a restart when its permission is kept,
     * so it is persisted here; without that the folder cannot be written to on the next start.
     */
    fun setLogFolder(context: Context, uri: Uri?) {
        try {
            if (uri == null) {
                PrefManager.setVal(PrefName.LogFolder, "")
            } else {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }.onFailure {
                    Log.e("Kiroku", "Could not keep access to the log folder: ${it.message}")
                }
                PrefManager.setVal(PrefName.LogFolder, uri.toString())
            }
        } catch (t: Throwable) {
            Log.e("Kiroku", "Could not save the log folder: ${t.message}")
            return
        }
        synchronized(this) {
            document = null
            documentDate = ""
            file = null
        }
    }

    /** Where today's log is written, shown in Settings so the file can be found. */
    fun logPath(): String? {
        if (logFolderUri() != null) return "log-${today()}.txt in the chosen folder"
        val dir = logDir ?: appContext?.getExternalFilesDir(null) ?: return null
        return File(dir, "log-${today()}.txt").absolutePath
    }

    /** The picked folder, or null when none is picked or it can no longer be opened. */
    private fun pickedFolder(context: Context): DocumentFile? {
        val tree = logFolderUri() ?: return null
        val root = runCatching { DocumentFile.fromTreeUri(context, tree) }.getOrNull()
        if (root == null || !root.isDirectory) {
            Log.e("Kiroku", "The chosen log folder cannot be opened: $tree")
            return null
        }
        return root
    }

    /** Today's log file inside the picked folder, creating it and dropping week-old logs. */
    @Synchronized
    private fun currentDocument(context: Context): DocumentFile? {
        val root = pickedFolder(context) ?: return null
        val day = today()
        if (documentDate != day) {
            document = null
            documentDate = day
        }
        document?.takeIf { it.exists() }?.let { return it }
        root.listFiles().forEach {
            val name = it.name ?: return@forEach
            if (!it.isFile || !name.startsWith("log-") || !name.endsWith(".txt")) return@forEach
            val age = (System.currentTimeMillis() - it.lastModified()) / 86400000
            if (age > 7) it.delete()
        }
        val name = "log-$day.txt"
        val target = root.findFile(name) ?: root.createFile("text/plain", name)
        document = target
        return target
    }

    /** Appends a line to the picked folder's log, or to the app's own log file. */
    private fun appendToLog(text: String) {
        if (!enabled()) return
        val context = appContext
        if (context != null && logFolderUri() != null) {
            val target = currentDocument(context) ?: return
            val stream = context.contentResolver.openOutputStream(target.uri, "wa")
                ?: throw IllegalStateException("cannot open ${target.uri}")
            stream.use { it.write(text.toByteArray()) }
            return
        }
        currentFile()?.appendText(text)
    }

    private fun enabled(): Boolean = try {
        PrefManager.getVal<Boolean>(PrefName.LogToFile)
    } catch (_: Exception) {
        false
    }

    /**
     * The file to append to, or null when logging to a file is off.
     *
     * The file used to be opened only from [init] at startup: on the next start it was never
     * reopened, and turning the setting on restarted the app before the preference had been
     * written, so the toggle often produced no file at all. Opening it on the first line instead
     * makes the setting take effect immediately, without a restart.
     */
    @Synchronized
    private fun currentFile(): File? {
        if (!enabled()) {
            // Turning the setting off stops writing to the file straight away.
            file = null
            return null
        }
        rolloverIfNeeded()
        if (file == null) {
            val context = appContext ?: return null
            openDayFile(context)
        }
        return file
    }

    private fun write(text: String) {
        loggerExecutor.execute {
            try {
                appendToLog(text)
            } catch (t: Throwable) {
                Log.e("Kiroku", "Writing the log file failed: ${t.message}")
            }
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
        if (!enabled() || file != null) return
        loggerExecutor.execute {
            try {
                appendToLog("log started\n" + getDeviceAndAppInfo(context))
            } catch (t: Throwable) {
                // Never let a failing device-info call crash the app at startup.
                Injekt.get<CrashlyticsInterface>()
                    .logException(if (t is Exception) t else Exception(t))
                Log.e("Kiroku", "Opening the log file failed: ${t.message}")
            }
        }
    }

    private val secretQuery = Regex(
        "([?&](token|access_token|api_key|apikey|auth|authorization|client_secret|password|pass|key)=)[^&\\s]+",
        RegexOption.IGNORE_CASE
    )
    private val bearerToken = Regex("Bearer [A-Za-z0-9\\-._~+/=]+")
    private val urlCredentials = Regex("(https?://[^/\\s:]+:)[^@\\s]+@")

    private fun settingsSnapshot(): String {
        return try {
            val dns = PrefManager.getVal<Int>(PrefName.DohProvider)
            val theme = PrefManager.getVal<String>(PrefName.Theme)
            val immersive = PrefManager.getVal<Boolean>(PrefName.ImmersiveMode)
            "dns=$dns theme=$theme immersive=$immersive"
        } catch (_: Exception) {
            "settings=n/a"
        }
    }

    private fun sanitize(text: String): String {
        var out = text
        out = urlCredentials.replace(out, "$1***@")
        out = bearerToken.replace(out, "Bearer ***")
        out = secretQuery.replace(out, "$1***")
        return out
    }

    private fun location(): String {
        val trace = Thread.currentThread().stackTrace.firstOrNull {
            val n = it.className
            !n.startsWith("ani.dantotsu.util.Logger") &&
                !n.startsWith("java.lang.Thread") &&
                !n.startsWith("dalvik.system.VMStack") &&
                !n.startsWith("kotlin.coroutines.jvm.internal")
        } ?: return "unknown"
        val simple = trace.className.substringAfterLast('.').substringBefore('$')
        val activity = try {
            App.currentActivity()?.javaClass?.simpleName
        } catch (_: Exception) {
            null
        }
        return if (activity != null) "$simple.${trace.methodName}:${trace.lineNumber} [$activity]"
        else "$simple.${trace.methodName}:${trace.lineNumber}"
    }

    private fun Level.logcatPriority(): Int = when (this) {
        Level.DEBUG -> Log.DEBUG
        Level.INFO -> Log.INFO
        Level.WARN -> Log.WARN
        Level.ERROR -> Log.ERROR
    }

    fun log(message: String, level: Level = Level.INFO) {
        val where = location()
        val line = "[${level.name}] $where | $message"
        // Logcat always gets the line: logging only to the file hid everything from logcat.
        Log.println(level.logcatPriority(), "Kiroku", line)
        write(sanitize("${Date()} | $line\n"))
    }

    fun breadcrumb(action: String) {
        log("[BREADCRUMB] $action", Level.INFO)
    }

    fun log(level: Int, message: String, tag: String = "Kiroku") {
        val where = location()
        Log.println(level, tag, message)
        write(sanitize("${Date()} | [${levelName(level)}] $where | $message\n"))
    }

    private fun levelName(level: Int): String = when (level) {
        Log.VERBOSE -> "VERBOSE"
        Log.DEBUG -> "DEBUG"
        Log.INFO -> "INFO"
        Log.WARN -> "WARN"
        Log.ERROR -> "ERROR"
        else -> "INFO"
    }
    fun log(e: Exception) = log(e as Throwable)

    fun log(e: Throwable) {
        val where = location()
        e.printStackTrace()
        write(
            sanitize(
                "${Date()} | [ERROR] $where | ${e.message} | ${settingsSnapshot()}\n" +
                    "${e.stackTraceToString()}\n"
            )
        )
    }

    fun uncaughtException(t: Thread, e: Throwable) {
        e.printStackTrace()
        write(
            sanitize(
                "${Date()} | [ERROR] thread=${t.name} | ${e.message} | ${settingsSnapshot()}\n" +
                    "${e.stackTraceToString()}\n"
            )
        )
    }

    fun shareLog(context: Context) {
        if (!enabled()) {
            snackString("Enable Log to File first")
            return
        }
        val uri = if (logFolderUri() != null) {
            currentDocument(context)?.uri
        } else {
            currentFile()?.takeIf { it.exists() }?.let {
                FileProvider.getUriForFile(
                    context,
                    "${BuildConfig.APPLICATION_ID}.provider",
                    it
                )
            }
        }
        if (uri == null) {
            snackString("No log file found")
            return
        }
        val shareIntent = Intent(Intent.ACTION_SEND)
        shareIntent.type = "text/plain"
        shareIntent.putExtra(Intent.EXTRA_STREAM, uri)
        shareIntent.putExtra(Intent.EXTRA_SUBJECT, "Log file")
        shareIntent.putExtra(Intent.EXTRA_TEXT, "Log file")
        shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(shareIntent, "Share log file"))
    }

    fun clearLog() {
        logDir?.listFiles { f -> f.name.startsWith("log-") && f.name.endsWith(".txt") }
            ?.forEach { it.delete() }
        file?.delete()
        file = null
        appContext?.let { context ->
            pickedFolder(context)?.listFiles()?.forEach { doc ->
                val name = doc.name ?: return@forEach
                if (doc.isFile && name.startsWith("log-") && name.endsWith(".txt")) {
                    doc.delete()
                }
            }
        }
        document = null
        documentDate = ""
    }

    fun getDeviceAndAppInfo(context: Context): String {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(context.packageName, 0)
        val versionName = pkgInfo.versionName
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode
        }

        return buildString {
            append("Date/time: ${Date()}\n")
            append("Device: ${Build.MODEL}\n")
            append("OS version: ${Build.VERSION.RELEASE}\n")
            append("App version: $versionName\n")
            append("App version code: $versionCode\n")
            append("SDK version: ${Build.VERSION.SDK_INT}\n")
            append("Manufacturer: ${Build.MANUFACTURER}\n")
            append("Brand: ${Build.BRAND}\n")
            append("Product: ${Build.PRODUCT}\n")
            append("Device: ${Build.DEVICE}\n")
            append("Hardware: ${Build.HARDWARE}\n")
            append("Host: ${Build.HOST}\n")
            append("ID: ${Build.ID}\n")
            append("Type: ${Build.TYPE}\n")
            append("User: ${Build.USER}\n")
            append("Tags: ${Build.TAGS}\n")
            append("Time: ${Build.TIME}\n")
            append("Radio: ${Build.getRadioVersion()}\n")
            append("Bootloader: ${Build.BOOTLOADER}\n")
            append("Board: ${Build.BOARD}\n")
            append("Fingerprint: ${Build.FINGERPRINT}\n")
            append("Supported ABIs: ${Build.SUPPORTED_ABIS.joinToString()}\n")
            append("Supported 32 bit ABIs: ${Build.SUPPORTED_32_BIT_ABIS.joinToString()}\n")
            append("Supported 64 bit ABIs: ${Build.SUPPORTED_64_BIT_ABIS.joinToString()}\n")
            append("Is emulator: ${Build.FINGERPRINT.contains("generic")}\n")
            append("--------------------------------\n")
        }
    }
}

class FinalExceptionHandler : Thread.UncaughtExceptionHandler {
    private val defaultUEH = Thread.getDefaultUncaughtExceptionHandler()
    private val MAX_STACK_TRACE_SIZE = 131071 //128 KB - 1

    override fun uncaughtException(t: Thread, e: Throwable) {
        val stackTraceString = Log.getStackTraceString(e)
        Injekt.get<CrashlyticsInterface>().logException(e)

        if (App.instance?.applicationContext != null) {
            App.instance?.applicationContext?.let {
                val lastLoadedActivity = App.instance?.mFTActivityLifecycleCallbacks?.lastActivity
                val report = StringBuilder()
                report.append(getDeviceAndAppInfo(it))
                report.append("Thread: ${t.name}\n")
                report.append("Activity: ${lastLoadedActivity}\n")
                report.append("Exception: ${e.message}\n")
                report.append("Stack trace:\n")
                report.append(stackTraceString)
                val reportString = report.toString()
                Logger.uncaughtException(t, Error(reportString))
                val intent = Intent(it, CrashActivity::class.java)
                if (reportString.length > MAX_STACK_TRACE_SIZE) {
                    val subStr = reportString.substring(0, MAX_STACK_TRACE_SIZE)
                    intent.putExtra("stackTrace", subStr)
                } else intent.putExtra("stackTrace", reportString)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                it.startActivity(intent)
            }
        } else {
            Logger.log("App context is null")
            Logger.uncaughtException(t, e)
        }

        defaultUEH?.uncaughtException(t, e)
        android.os.Process.killProcess(android.os.Process.myPid())
        exitProcess(10)
    }
}