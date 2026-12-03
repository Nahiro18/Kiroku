package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import ani.dantotsu.media.MediaNameAdapter
import ani.dantotsu.runtime.KotatsuRuntime
import com.universalruntime.core.model.ExtensionInfo
import com.universalruntime.core.model.MediaItem
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga

/**
 * Manga parser backed by a Kotatsu plugin executed by the Kiroku Extension Runtime.
 *
 * The runtime returns the same upstream models it uses for Aniyomi sources, so the mapping is the
 * same shape as [DynamicMangaParser]: search results become [ShowResponse]s, chapters become
 * [MangaChapter]s (oldest first) and pages become [MangaImage]s.
 */
class KotatsuMangaParser(private val source: ExtensionInfo) : MangaParser() {

    override val name: String = source.name
    override val saveName: String = "Kotatsu: ${source.name}"
    override val hostUrl: String = source.baseUrl
    override val isNSFW: Boolean = source.isNsfw
    override val language: String = source.language.ifBlank { "English" }

    val iconUrl: String? = source.iconUrl

    override suspend fun search(query: String): List<ShowResponse> =
        KotatsuRuntime.search(source, query).items.map { item ->
            val sManga = SManga.create().apply {
                title = item.title
                url = item.url
                thumbnail_url = item.cover
                author = item.author
                artist = item.artist
                description = item.description
                genre = item.genres.joinToString(", ")
            }
            ShowResponse(
                name = item.title,
                link = item.url,
                coverUrl = item.cover.orEmpty(),
                sManga = sManga,
            )
        }

    override suspend fun loadChapters(
        mangaLink: String,
        extra: Map<String, String>?,
        sManga: SManga,
    ): List<MangaChapter> {
        val details = KotatsuRuntime.detail(
            source,
            MediaItem(url = mangaLink, title = sManga.title, cover = sManga.thumbnail_url),
        )
        // The runtime reports the newest chapter first, like every other source Kiroku reads.
        return details.episodes.reversed().map { episode ->
            val sChapter = SChapter.create().apply {
                name = episode.name
                url = episode.url
                chapter_number = episode.number ?: -1f
                date_upload = 0L
                scanlator = episode.scanlator
            }
            MangaChapter(
                number = chapterNumber(episode.name, episode.number),
                link = episode.url,
                title = episode.name,
                description = episode.description,
                scanlator = episode.scanlator ?: "Unknown",
                sChapter = sChapter,
                date = null,
            )
        }
    }

    override suspend fun loadImages(chapterLink: String, sChapter: SChapter): List<MangaImage> =
        KotatsuRuntime.pages(source, chapterLink, sChapter.name).mapIndexed { index, page ->
            MangaImage(
                url = FileUrl(page.url, page.headers),
                useTransformation = false,
                page = Page(index, page.url, page.url),
            )
        }

    private fun chapterNumber(name: String, number: Float?): String {
        if (number != null && number >= 0f) {
            return number.toString().cleanEpisodeNumber()
        }
        return MediaNameAdapter.findChapterNumber(name)?.let { it.toString().cleanEpisodeNumber() }
            ?: name
    }
}
