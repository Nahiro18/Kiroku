package ani.dantotsu.settings.extensionmanager

import android.graphics.drawable.Drawable

/**
 * One extension entry rendered by the Sources screen.
 *
 * Entries come from different managers (Aniyomi runtime, CloudStream, manga and novel
 * extensions), so the actions are carried as lambdas instead of re-resolving the source
 * object in the adapter.
 */
data class ExtensionItem(
    val key: String,
    val name: String,
    val version: String,
    val language: String,
    val engine: ExtensionEngine,
    val installed: Boolean,
    val icon: Drawable? = null,
    val iconUrl: String? = null,
    val pinned: Boolean = false,
    val updateAvailable: Boolean = false,
    val onTogglePin: (() -> Unit)? = null,
    val onRemove: (() -> Unit)? = null,
    val onInstall: (() -> Unit)? = null,
    val onConfigure: (() -> Unit)? = null,
)

/** A row of the grouped extension list: either a language section header or an entry. */
sealed interface ExtensionRow {
    data class Section(val title: String, val count: Int, val collapsed: Boolean) : ExtensionRow
    data class Entry(val item: ExtensionItem) : ExtensionRow
}
