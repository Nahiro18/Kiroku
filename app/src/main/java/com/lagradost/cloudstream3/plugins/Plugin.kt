package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources

/**
 * Compatibility copy of the Cloudstream plugin base class.
 *
 * The official class lives in the Cloudstream app module, not in the plugin library, but plugins
 * extend it and call `load(context)`. Keeping the same package, name and signatures lets those
 * plugin classes load against this app.
 */
abstract class Plugin : BasePlugin() {

    /** Called when the plugin is loaded. */
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    /** Resources of the plugin, when its manifest asks for them. */
    var resources: Resources? = null

    /** Custom settings screen of the plugin, when it offers one. */
    var openSettings: ((context: Context) -> Unit)? = null
}
