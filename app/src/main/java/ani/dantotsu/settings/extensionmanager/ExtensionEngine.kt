package ani.dantotsu.settings.extensionmanager

import androidx.annotation.DrawableRes
import ani.dantotsu.R
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName

/**
 * External extension runtime engines shown in the Sources screen.
 *
 * The enable state is persisted per engine and is used both for the "All Engines" filter
 * and to hide the entries of a disabled engine from the catalogs.
 */
enum class ExtensionEngine(
    val label: String,
    val description: String,
    @DrawableRes val icon: Int,
    val preference: PrefName,
) {
    MANGAYOMI(
        label = "Mangayomi",
        description = "External runtime engine for Anime & Manga extensions",
        icon = R.drawable.ic_round_view_column_24,
        preference = PrefName.EngineMangayomi,
    ),
    TACHIYOMI(
        label = "Tachiyomi / Aniyomi",
        description = "External runtime engine for Manga & Anime extensions",
        icon = R.drawable.ic_round_video_library_24,
        preference = PrefName.EngineTachiyomi,
    ),
    CLOUDSTREAM(
        label = "CloudStream",
        description = "External runtime engine for Video streaming extensions",
        icon = R.drawable.ic_round_dns_24,
        preference = PrefName.EngineCloudStream,
    ),
    KOTATSU(
        label = "Kotatsu",
        description = "External runtime engine for Manga reading extensions",
        icon = R.drawable.ic_round_menu_book_24,
        preference = PrefName.EngineKotatsu,
    ),
    SORA(
        label = "Sora",
        description = "External runtime engine for Novel & Anime extensions",
        icon = R.drawable.ic_round_book_24,
        preference = PrefName.EngineSora,
    ),
    ;

    val isEnabled: Boolean
        get() = PrefManager.getVal<Boolean>(preference)

    fun setEnabled(enabled: Boolean) {
        PrefManager.setVal(preference, enabled)
    }

    /** Engine name shown on the bottom sheet, including the "Engine" suffix. */
    val sheetLabel: String get() = "$label Engine"
}
