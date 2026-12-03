package ani.dantotsu

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.app.Application
import ani.dantotsu.addons.download.DownloadAddonManager
import ani.dantotsu.addons.torrent.TorrentAddonManager
import ani.dantotsu.aniyomi.anime.custom.AppModule
import ani.dantotsu.aniyomi.anime.custom.PreferenceModule
import ani.dantotsu.cloudstream.CloudStreamExtensionManager
import ani.dantotsu.cloudstream.CloudStreamRepositoryManager
import ani.dantotsu.cloudstream.CloudStreamRuntime
import ani.dantotsu.connections.comments.CommentsAPI
import ani.dantotsu.connections.crashlytics.CrashlyticsInterface
import ani.dantotsu.notifications.TaskScheduler
import ani.dantotsu.others.DisabledReports
import ani.dantotsu.parsers.AnimeSources
import ani.dantotsu.parsers.MangaSources
import ani.dantotsu.parsers.NovelSources
import ani.dantotsu.parsers.novel.NovelExtensionManager
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.runtime.KotatsuRuntime
import ani.dantotsu.settings.SettingsActivity
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.util.FinalExceptionHandler
import ani.dantotsu.util.Logger
import com.google.android.material.color.DynamicColors
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.manga.MangaExtensionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get


@SuppressLint("StaticFieldLeak")
class App : Application() {
    private lateinit var mangaExtensionManager: MangaExtensionManager
    private lateinit var novelExtensionManager: NovelExtensionManager
    private lateinit var lnReaderPluginManager: ani.dantotsu.parsers.novel.lnreader.LnReaderPluginManager
    private lateinit var lnReaderJsExecutor: ani.dantotsu.parsers.novel.lnreader.LnReaderJsExecutor
    private lateinit var torrentAddonManager: TorrentAddonManager
    private lateinit var downloadAddonManager: DownloadAddonManager

    init {
        instance = this
    }

    val mFTActivityLifecycleCallbacks = FTActivityLifecycleCallbacks()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        PrefManager.init(this)

        val crashlytics =
            ani.dantotsu.connections.crashlytics.CrashlyticsFactory.createCrashlytics()
        Injekt.addSingletonFactory<CrashlyticsInterface> { crashlytics }
        crashlytics.initialize(this)
        Logger.init(this)
        Thread.setDefaultUncaughtExceptionHandler(FinalExceptionHandler())
        Logger.log(Log.WARN, "App: Logging started")

        Injekt.importModule(AppModule(this))
        Injekt.importModule(PreferenceModule(this))


        val useMaterialYou: Boolean = PrefManager.getVal(PrefName.UseMaterialYou)
        if (useMaterialYou) {
            DynamicColors.applyToActivitiesIfAvailable(this)
        }
        registerActivityLifecycleCallbacks(mFTActivityLifecycleCallbacks)

        crashlytics.setCrashlyticsCollectionEnabled(!DisabledReports)
        (PrefManager.getVal(PrefName.SharedUserID) as Boolean).let {
            if (!it) return@let
            val dUsername = PrefManager.getVal(PrefName.DiscordUserName, null as String?)
            val aUsername = PrefManager.getVal(PrefName.AnilistUserName, null as String?)
            if (dUsername != null) {
                crashlytics.setCustomKey("dUsername", dUsername)
            }
            if (aUsername != null) {
                crashlytics.setCustomKey("aUsername", aUsername)
            }
        }
        crashlytics.setCustomKey("device Info", SettingsActivity.getDeviceInfo())

        initializeNetwork()

        // Earlier builds shipped an Aniyomi repository as the anime default. The user brings their
        // own repositories now, so drop that entry from installs that still carry it.
        runCatching {
            val pref = PrefName.AnimeExtensionRepos
            val repos = PrefManager.getVal<Set<String>>(pref)
            val cleaned = repos.filterNot { it.contains("salmanbappi", ignoreCase = true) }.toSet()
            if (cleaned != repos) PrefManager.setVal(pref, cleaned)
        }

        setupNotificationChannels()
        if (!LogcatLogger.isInstalled) {
            LogcatLogger.install(AndroidLogcatLogger(LogPriority.VERBOSE))
        }

        if (PrefManager.getVal<Int>(PrefName.CommentsEnabled) == 0) {
            if (BuildConfig.FLAVOR.contains("fdroid")) {
                PrefManager.setVal(PrefName.CommentsEnabled, 2)
            } else {
                PrefManager.setVal(PrefName.CommentsEnabled, 1)
            }
        }

        applicationScope.launch {
            // Anime extensions (Aniyomi and CloudStream) are executed by the Kiroku Extension
            // Runtime in its own process; the app only keeps the resulting sources.
            AnimeSources.init()
        }
        applicationScope.launch {
            // CloudStream plugins are loaded from private storage, independently of the
            // Aniyomi extension APKs. Reloading them refreshes the shared source list.
            CloudStreamExtensionManager.initialize()
            CloudStreamRuntime.onProvidersChanged = { AnimeSources.refresh() }
            CloudStreamRuntime.reload()
            CloudStreamRepositoryManager.refresh()
            // A plugin that fell behind the site's markup returns no results at all, so keep the
            // installed ones on the version their repository advertises, like CloudStream does.
            runCatching {
                CloudStreamExtensionManager.updateInstalled(
                    CloudStreamRepositoryManager.available.value
                )
            }.onFailure { Logger.log("CloudStream: plugin update failed: ${it.message}") }
        }
        applicationScope.launch {
            // Aniyomi extensions are executed by the AnymeX runtime, which is loaded into this
            // process on first use. The runtime is optional: without it the built-in sources keep
            // working. Sources appear once the runtime reports them, hence the refresh callback.
            ExtensionRuntime.onExtensionsChanged = { AnimeSources.refresh() }
            // The engine switch only picks the install path, so the runtime is always connected:
            // installed sources must show up in the catalogs whatever the switch says.
            ExtensionRuntime.connect()
        }
        applicationScope.launch {
            // Kotatsu parsers live in their own folder and are scanned by the runtime, so the
            // list has to be read before MangaSources starts observing it.
            runCatching { KotatsuRuntime.refresh() }
        }
        applicationScope.launch {
            mangaExtensionManager = Injekt.get()
            mangaExtensionManager.findAvailableExtensions()
            Logger.log("Manga Extensions: ${mangaExtensionManager.installedExtensionsFlow.first().map { it.name }}")
            MangaSources.init(mangaExtensionManager.installedExtensionsFlow)
        }
        applicationScope.launch {
            novelExtensionManager = Injekt.get()
            lnReaderPluginManager = Injekt.get()
            lnReaderJsExecutor = Injekt.get()
            
            novelExtensionManager.findAvailableExtensions()
            lnReaderPluginManager.fetchAvailablePlugins()
            
            Logger.log("Novel Extensions: ${novelExtensionManager.installedExtensionsFlow.first()}")
            NovelSources.init(
                novelExtensionManager.installedExtensionsFlow,
                lnReaderPluginManager.installedPlugins,
                lnReaderPluginManager,
                lnReaderJsExecutor
            )
        }
        applicationScope.launch {
            if (PrefManager.getVal<Int>(PrefName.CommentsEnabled) == 1) {
                CommentsAPI.fetchAuthToken(this@App)
            }

            val useAlarmManager = PrefManager.getVal<Boolean>(PrefName.UseAlarmManager)
            val scheduler = TaskScheduler.create(this@App, useAlarmManager)
            try {
                scheduler.scheduleAllTasks(this@App)
            } catch (e: IllegalStateException) {
                Logger.log("Failed to schedule tasks")
                Logger.log(e)
            }
        }
        // Initialize the addon managers so installed download/torrent addons are detected and their
        // install/update/uninstall listeners are registered at startup.
        applicationScope.launch {
            kotlinx.coroutines.delay(3000)
            downloadAddonManager = Injekt.get()
            downloadAddonManager.init()
            torrentAddonManager = Injekt.get()
            torrentAddonManager.init()
        }
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            Logger.log("Failed to modify notification channels")
            Logger.log(e)
        }
    }

    inner class FTActivityLifecycleCallbacks : ActivityLifecycleCallbacks {
        var currentActivity: Activity? = null
        var lastActivity: String? = null

        // Keeps one focus listener per activity so system bars are re-hidden
        // every time the window regains focus while Immersive Mode is enabled.
        private val immersiveFocusListeners = java.util.WeakHashMap<Activity, android.view.ViewTreeObserver.OnWindowFocusChangeListener>()

        override fun onActivityCreated(p0: Activity, p1: Bundle?) {
            lastActivity = p0.javaClass.simpleName
            Logger.breadcrumb("Opened ${p0.javaClass.simpleName}")
        }

        override fun onActivityStarted(p0: Activity) {
            currentActivity = p0
        }

        override fun onActivityResumed(p0: Activity) {
            currentActivity = p0
            applyImmersiveMode(p0)
        }

        private fun applyImmersiveMode(activity: Activity) {
            if (!PrefManager.getVal<Boolean>(PrefName.ImmersiveMode)) return
            activity.hideSystemBarsExtendView()
            if (!immersiveFocusListeners.containsKey(activity)) {
                val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                    if (hasFocus && PrefManager.getVal<Boolean>(PrefName.ImmersiveMode)) {
                        activity.hideSystemBarsExtendView()
                    }
                }
                immersiveFocusListeners[activity] = listener
                activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            }
        }

        override fun onActivityPaused(p0: Activity) {}
        override fun onActivityStopped(p0: Activity) {}
        override fun onActivitySaveInstanceState(p0: Activity, p1: Bundle) {}
        override fun onActivityDestroyed(p0: Activity) {
            immersiveFocusListeners.remove(p0)?.let {
                p0.window?.decorView?.viewTreeObserver?.apply {
                    if (isAlive) removeOnWindowFocusChangeListener(it)
                }
            }
        }
    }

    companion object {
        var instance: App? = null

        /** Reference to the application context.
         *
         * USE WITH EXTREME CAUTION!**/
        var context: Context? = null
        fun currentContext(): Context? {
            return instance?.mFTActivityLifecycleCallbacks?.currentActivity ?: context
        }

        fun currentActivity(): Activity? {
            return instance?.mFTActivityLifecycleCallbacks?.currentActivity
        }
    }
}