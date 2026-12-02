package com.lagradost.cloudstream3.actions

/**
 * CloudStream's custom player-action base class.
 *
 * Like [com.lagradost.cloudstream3.plugins.Plugin] it lives in the CloudStream *app* module and is
 * therefore missing from the published `library-android` artifact. Extensions that register their
 * own action call `Plugin.registerVideoClickAction` from `load()`, and that call cannot be linked
 * without this type — the whole plugin then failed to load and registered no provider at all.
 *
 * The actions themselves are never used: Kiroku has its own player, so only the registration path
 * has to exist for those extensions to load.
 */
open class VideoClickAction {
    /** Full path of the plugin that registered this action, set by the host. */
    var sourcePlugin: String? = null
}

/** Registry of the actions the loaded plugins added, mirroring CloudStream's holder. */
object VideoClickActionHolder {
    val allVideoClickActions: MutableList<VideoClickAction> = mutableListOf()
}
