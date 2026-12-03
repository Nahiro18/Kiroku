package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources
import com.lagradost.cloudstream3.actions.VideoClickAction
import com.lagradost.cloudstream3.actions.VideoClickActionHolder

/**
 * CloudStream's plugin base class.
 *
 * Plugins are compiled against `com.lagradost.cloudstream3.plugins.Plugin`, which lives in the
 * CloudStream *app* module and is therefore missing from the published `library-android`
 * artifact Kiroku depends on. A plugin class cannot be linked without its superclass, so the
 * class loader failed with
 * `Didn't find class "…" on path: DexPathList[[…]]` even though the dex contains the class.
 *
 * This mirrors `app/src/main/java/com/lagradost/cloudstream3/plugins/Plugin.kt` from CloudStream
 * v4.7.0 (the version of the library Kiroku bundles).
 */
abstract class Plugin : BasePlugin() {

    /** Called when the plugin is loaded. Falls back to the cross-platform [load]. */
    open fun load(context: Context) {
        load()
    }

    /**
     * Registers a custom player action.
     *
     * Extensions call this from `load()`; without the method the call threw `NoSuchMethodError`
     * and the plugin registered no provider. The actions are collected but not offered, because
     * Kiroku plays links with its own player.
     */
    fun registerVideoClickAction(element: VideoClickAction) {
        element.sourcePlugin = filename
        synchronized(VideoClickActionHolder.allVideoClickActions) {
            VideoClickActionHolder.allVideoClickActions.add(element)
        }
    }

    /** Resources of the plugin APK, set by the host before [load] when it ships resources. */
    var resources: Resources? = null

    /** Lets a plugin add its own settings screen to the app. */
    var openSettings: ((context: Context) -> Unit)? = null
}
