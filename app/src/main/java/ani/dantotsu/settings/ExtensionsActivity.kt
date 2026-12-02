package ani.dantotsu.settings

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudStreamExtensionManager
import ani.dantotsu.cloudstream.CloudStreamRepositoryManager
import ani.dantotsu.databinding.ActivityExtensionsBinding
import ani.dantotsu.initActivity
import ani.dantotsu.navBarHeight
import ani.dantotsu.others.LanguageMapper
import ani.dantotsu.others.LanguageMapper.Companion.getLanguageName
import ani.dantotsu.parsers.AnimeSources
import ani.dantotsu.parsers.MangaSources
import ani.dantotsu.parsers.novel.NovelExtensionManager
import ani.dantotsu.runtime.ExtensionRuntime
import ani.dantotsu.runtime.KotatsuRuntime
import ani.dantotsu.settings.extensionmanager.ExtensionEngine
import ani.dantotsu.settings.extensionmanager.ExtensionItem
import ani.dantotsu.settings.extensionmanager.ExtensionManagerAdapter
import ani.dantotsu.settings.extensionmanager.ExtensionRow
import ani.dantotsu.settings.extensionmanager.ExtensionsQuickGuideBottomSheet
import ani.dantotsu.settings.extensionmanager.ManageEnginesBottomSheet
import ani.dantotsu.settings.extensionmanager.ManageRepositoriesBottomSheet
import ani.dantotsu.settings.extensionprefs.MangaSourcePreferencesFragment
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.snackString
import ani.dantotsu.statusBarHeight
import ani.dantotsu.themes.ThemeManager
import ani.dantotsu.util.Logger
import ani.dantotsu.util.customAlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import com.universalruntime.core.model.ExtensionInfo
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.extension.api.ExtensionGithubApi
import eu.kanade.tachiyomi.extension.manga.MangaExtensionManager
import eu.kanade.tachiyomi.extension.manga.model.MangaExtension
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.ConfigurableSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import rx.android.schedulers.AndroidSchedulers
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Sources screen (Extensions & Catalogs).
 *
 * Replaces the old four-tab extension browser with a single screen that switches between
 * installed and available extensions, filters by engine and language, groups the entries by
 * language and exposes the engine/repository managers in bottom sheets.
 */
class ExtensionsActivity : AppCompatActivity() {

    private enum class Tab { ANIME, MANGA, NOVEL }

    private lateinit var binding: ActivityExtensionsBinding
    private val mangaExtensionManager: MangaExtensionManager = Injekt.get()
    private val novelExtensionManager: NovelExtensionManager = Injekt.get()
    private val githubApi = ExtensionGithubApi()
    private val networkService: NetworkHelper = Injekt.get()

    /** Aniyomi anime extensions offered by the repositories in [PrefName.AnimeExtensionRepos]. */
    private val animeAvailableExtensions = MutableStateFlow<List<AnimeExtension.Available>>(emptyList())
    private val catalogLoaded = mutableSetOf<Tab>()
    private val catalogLoading = mutableSetOf<Tab>()
    private var catalogReloadRequested = false

    private val adapter = ExtensionManagerAdapter { section ->
        val key = sectionKey(section.title)
        if (!collapsedSections.add(key)) collapsedSections.remove(key)
        rebuild()
    }

    private var currentTab = Tab.ANIME
    private var showInstalled = true
    private var engineFilter: ExtensionEngine? = null
    private var languageFilter: String? = null
    private var searchQuery: String = ""
    private val collapsedSections = mutableSetOf<String>()
    private var novelTabVisible = false
    private var updatingTabs = false

    /** True while the system uninstaller is open for an extension installed as an app. */
    private var awaitingPackageUninstall = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager(this).applyTheme()
        initActivity(this)
        binding = ActivityExtensionsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.contentRoot.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            topMargin = statusBarHeight
            bottomMargin = navBarHeight
        }

        binding.extensionsRecyclerView.layoutManager = LinearLayoutManager(this)
        binding.extensionsRecyclerView.adapter = adapter

        binding.extensionsBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.headerReposButton.setOnClickListener { showRepositories() }
        binding.headerInfoButton.setOnClickListener { showQuickGuide() }

        setupSegments()
        setupFilterButtons()
        setupTabs()
        setupSearch()
        setupBottomActions()

        observeExtensionSources()
        connectRuntime()
        ensureCatalogLoaded()
        rebuild()
    }

    // ------------------------------------------------------------ setup

    private fun setupSegments() {
        binding.segmentGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val installed = checkedId == R.id.segmentInstalled
            if (installed == showInstalled) return@addOnButtonCheckedListener
            showInstalled = installed
            ensureCatalogLoaded()
            rebuild()
        }
    }

    private fun setupFilterButtons() {
        binding.engineFilterButton.setOnClickListener { showEngineFilter() }
        binding.languageFilterButton.setOnClickListener { showLanguageFilter() }
    }

    private fun setupTabs() {
        with(binding.contentTabs) {
            removeAllTabs()
            addTab(newTab().setText(R.string.ext_mgr_anime))
            addTab(newTab().setText(R.string.ext_mgr_manga))
            addTab(newTab().setText(R.string.ext_mgr_novel))
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    if (updatingTabs) return
                    val selected = when (tab.position) {
                        1 -> Tab.MANGA
                        2 -> Tab.NOVEL
                        else -> Tab.ANIME
                    }
                    if (selected == currentTab) return
                    currentTab = selected
                    languageFilter = null
                    ensureCatalogLoaded()
                    rebuild()
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
        }
    }

    private fun setupSearch() {
        binding.searchFab.setOnClickListener { setSearchVisible(true) }
        binding.closeSearchButton.setOnClickListener { setSearchVisible(false) }
        binding.searchInput.doAfterTextChanged { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            rebuild()
        }
    }

    private fun setupBottomActions() {
        binding.manageEnginesButton.setOnClickListener {
            ManageEnginesBottomSheet.newInstance { rebuild() }
                .show(supportFragmentManager, "manage_engines")
        }
        binding.manageReposButton.setOnClickListener { showRepositories() }
    }

    private fun setSearchVisible(visible: Boolean) {
        binding.searchBar.isVisible = visible
        binding.searchFab.isVisible = !visible
        if (visible) {
            binding.searchInput.requestFocus()
            binding.searchInput.showKeyboard()
        } else {
            binding.searchInput.setText("")
            binding.searchInput.hideKeyboard()
            searchQuery = ""
        }
    }

    private fun observeExtensionSources() {
        lifecycleScope.launch {
            mangaExtensionManager.installedExtensionsFlow.collect { rebuild() }
        }
        lifecycleScope.launch {
            mangaExtensionManager.availableExtensionsFlow.collect { rebuild() }
        }
        lifecycleScope.launch {
            novelExtensionManager.installedExtensionsFlow.collect { rebuild() }
        }
        lifecycleScope.launch {
            novelExtensionManager.availableExtensionsFlow.collect { rebuild() }
        }
        lifecycleScope.launch {
            ExtensionRuntime.sources.collect { rebuild() }
        }
        lifecycleScope.launch {
            CloudStreamExtensionManager.installed.collect { rebuild() }
        }
        lifecycleScope.launch {
            CloudStreamRepositoryManager.available.collect { rebuild() }
        }
        lifecycleScope.launch {
            animeAvailableExtensions.collect { rebuild() }
        }
        lifecycleScope.launch {
            KotatsuRuntime.sources.collect { rebuild() }
        }
    }

    /**
     * The installed list is filled by the extension runtime, which connects asynchronously at
     * startup. Opening this screen before that finishes showed an empty "Installed" list, so the
     * screen asks the runtime to connect as soon as it appears — also while the Tachiyomi engine
     * is switched off, because that switch hides catalogs, not what is already installed.
     */
    private fun connectRuntime() {
        lifecycleScope.launch {
            if (!ExtensionRuntime.isReady()) {
                runCatching { ExtensionRuntime.connect() }
            }
            // Kotatsu parsers are listed by the same runtime; read them once it is up.
            runCatching { KotatsuRuntime.refresh() }
        }
    }

    // ------------------------------------------------------- data lists

    private fun itemsFor(tab: Tab, installed: Boolean): List<ExtensionItem> = when (tab) {
        Tab.ANIME -> if (installed) animeInstalled() else animeAvailable()
        Tab.MANGA -> if (installed) mangaInstalled() else mangaAvailable()
        Tab.NOVEL -> if (installed) novelInstalled() else novelAvailable()
    }

    private fun animeInstalled(): List<ExtensionItem> = buildList {
        // Installed sources are read from disk whatever the engine switch says: turning the
        // engine off hides catalogs, never the extensions that are already installed.
        ExtensionRuntime.sources.value.forEach { source ->
                add(
                    ExtensionItem(
                        key = "runtime:${source.packageName ?: source.sourceId}",
                        name = source.name,
                        version = source.version?.takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty(),
                        language = source.language,
                        engine = ExtensionEngine.TACHIYOMI,
                        installed = true,
                        iconUrl = source.iconUrl,
                        updateAvailable = source.hasUpdate,
                        pinned = AnimeSources.pinnedAnimeSources.contains(source.name),
                        onTogglePin = { toggleAnimePin(source.name) },
                        onRemove = { removeAnime(source) },
                    )
                )
            }
        CloudStreamExtensionManager.installed.value.forEach { plugin ->
            add(
                ExtensionItem(
                    key = "cloudstream:${plugin.internalName}",
                    name = plugin.displayName,
                    version = "v${plugin.version}",
                    language = plugin.language,
                    engine = ExtensionEngine.CLOUDSTREAM,
                    installed = true,
                    iconUrl = plugin.iconUrl,
                    pinned = AnimeSources.pinnedAnimeSources.contains(plugin.displayName),
                    onTogglePin = { toggleAnimePin(plugin.displayName) },
                    onRemove = {
                        lifecycleScope.launch {
                            CloudStreamExtensionManager.uninstall(plugin.internalName)
                            snackString(getString(R.string.ext_mgr_removed, plugin.displayName))
                            rebuild()
                        }
                    },
                )
            )
        }
    }

    private fun animeAvailable(): List<ExtensionItem> {
        val installedCloudStream = CloudStreamExtensionManager.installed.value
            .map { it.internalName.lowercase() }
            .toSet()
        val cloudStream = CloudStreamRepositoryManager.available.value
            .filterNot { installedCloudStream.contains(it.internalName.lowercase()) }
            .map { plugin ->
                ExtensionItem(
                    key = "cloudstream-available:${plugin.internalName}",
                    name = plugin.displayName,
                    version = "v${plugin.version}",
                    language = plugin.language,
                    engine = ExtensionEngine.CLOUDSTREAM,
                    installed = false,
                    iconUrl = plugin.iconUrl,
                    onInstall = {
                        snackString(getString(R.string.ext_mgr_installing, plugin.displayName))
                        lifecycleScope.launch {
                            val result = CloudStreamExtensionManager.install(plugin)
                            snackString(
                                result.fold(
                                    onSuccess = {
                                        getString(R.string.ext_mgr_installed_ok, plugin.displayName)
                                    },
                                    onFailure = {
                                        getString(R.string.ext_mgr_install_failed, plugin.displayName)
                                    },
                                )
                            )
                            rebuild()
                        }
                    },
                )
            }

        val installedAniyomi = ExtensionRuntime.sources.value
            .mapNotNull { it.packageName?.lowercase() }
            .toSet()
        val aniyomi = animeAvailableExtensions.value
            .filterNot { installedAniyomi.contains(it.pkgName.lowercase()) }
            .map { extension ->
                ExtensionItem(
                    key = "aniyomi-available:${extension.pkgName}",
                    name = extension.name,
                    version = "v${extension.versionName}",
                    language = extension.lang,
                    engine = ExtensionEngine.TACHIYOMI,
                    installed = false,
                    iconUrl = extension.iconUrl,
                    onInstall = { installAnime(extension) },
                )
            }
        return cloudStream + aniyomi
    }

    private fun mangaInstalled(): List<ExtensionItem> = buildList {
        // Kotatsu parsers are manga sources too, so they belong in the same installed list. They
        // are listed from disk even while the Kotatsu engine is switched off, so switching an
        // engine off never makes installed parsers look uninstalled.
        KotatsuRuntime.sources.value.forEach { source ->
            add(
                ExtensionItem(
                    key = "kotatsu:${source.sourceId}",
                    name = source.name,
                    version = source.version?.takeIf { it.isNotBlank() }
                        ?.let { "v$it" }
                        .orEmpty(),
                    language = source.language,
                    engine = ExtensionEngine.KOTATSU,
                    installed = true,
                    iconUrl = source.iconUrl,
                    onRemove = {
                        lifecycleScope.launch {
                            KotatsuRuntime.uninstall(source)
                            snackString(getString(R.string.ext_mgr_removed, source.name))
                            rebuild()
                        }
                    },
                )
            )
        }
        addAll(
            mangaExtensionManager.installedExtensionsFlow.value.map { extension ->
                ExtensionItem(
                    key = "manga:${extension.pkgName}",
                    name = extension.name,
                    version = "v${extension.versionName}",
                    language = extension.lang,
                    engine = ExtensionEngine.TACHIYOMI,
                    installed = true,
                    icon = extension.icon,
                    pinned = MangaSources.pinnedMangaSources.contains(extension.name),
                    updateAvailable = extension.hasUpdate,
                    onTogglePin = { toggleMangaPin(extension.name) },
                    onRemove = { confirmUninstall(extension.name) { uninstallManga(extension) } },
                    onConfigure = { openMangaPreferences(extension) },
                )
            }
        )
    }

    private fun mangaAvailable(): List<ExtensionItem> {
        val installed = mangaExtensionManager.installedExtensionsFlow.value
            .map { it.pkgName }
            .toSet()
        return mangaExtensionManager.availableExtensionsFlow.value
            .filterNot { installed.contains(it.pkgName) }
            .map { extension ->
                ExtensionItem(
                    key = "manga-available:${extension.pkgName}",
                    name = extension.name,
                    version = "v${extension.versionName}",
                    language = extension.lang,
                    engine = ExtensionEngine.TACHIYOMI,
                    installed = false,
                    iconUrl = extension.iconUrl,
                    onInstall = { installManga(extension) },
                )
            }
    }

    private fun novelInstalled(): List<ExtensionItem> =
        novelExtensionManager.installedExtensionsFlow.value.map { extension ->
            ExtensionItem(
                key = "novel:${extension.pkgName}",
                name = extension.name,
                version = "v${extension.versionName}",
                language = "all",
                engine = ExtensionEngine.TACHIYOMI,
                installed = true,
                icon = extension.icon,
                updateAvailable = extension.hasUpdate,
                onRemove = { confirmUninstall(extension.name) { uninstallNovel(extension) } },
            )
        }

    private fun novelAvailable(): List<ExtensionItem> {
        val installed = novelExtensionManager.installedExtensionsFlow.value
            .map { it.pkgName }
            .toSet()
        return novelExtensionManager.availableExtensionsFlow.value
            .filterNot { installed.contains(it.pkgName) }
            .map { extension ->
                ExtensionItem(
                    key = "novel-available:${extension.pkgName}",
                    name = extension.name,
                    version = "v${extension.versionName}",
                    language = "all",
                    engine = ExtensionEngine.TACHIYOMI,
                    installed = false,
                    iconUrl = extension.iconUrl,
                    onInstall = { installNovel(extension) },
                )
            }
    }

    // ---------------------------------------------------------- rebuild

    private fun rebuild() {
        if (!::binding.isInitialized) return
        updateNovelTab()

        val allItems = itemsFor(currentTab, showInstalled)
        // Installed extensions are files on the device and stay listed whatever the engine
        // switch says; an engine switch only keeps its sources out of the catalogs.
        val visibleItems = allItems
            .filter { engineFilter == null || it.engine == engineFilter }
            .filter { languageFilter == null || it.language.ifBlank { "all" } == languageFilter }
            .filter { searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true) }
            .sortedBy { it.name.lowercase() }

        adapter.submit(buildRows(visibleItems))
        binding.extensionsRecyclerView.isVisible = visibleItems.isNotEmpty()
        binding.emptyState.isVisible = visibleItems.isEmpty()
        updateEmptyState()
        updateSegmentLabels()
        styleSegments()
        updateTabBadges()
        updateFilterLabels()
    }

    private fun buildRows(items: List<ExtensionItem>): List<ExtensionRow> {
        if (items.isEmpty()) return emptyList()
        val grouped = items.groupBy { it.language.ifBlank { "all" }.lowercase() }
        val orderedLanguages = grouped.keys.sortedWith(
            compareBy<String> { it != "all" }.thenBy { it }
        )
        val rows = mutableListOf<ExtensionRow>()
        orderedLanguages.forEach { language ->
            val entries = grouped[language].orEmpty().sortedBy { it.name.lowercase() }
            val title = if (language == "all") {
                getString(R.string.ext_mgr_all_languages_short)
            } else {
                language.uppercase()
            }
            val collapsed = collapsedSections.contains(sectionKey(title))
            rows.add(ExtensionRow.Section(title, entries.size, collapsed))
            if (!collapsed) {
                entries.forEach { rows.add(ExtensionRow.Entry(it)) }
            }
        }
        return rows
    }

    private fun sectionKey(title: String) = "${currentTab.name}:$title"

    private fun updateNovelTab() {
        val hasNovels = novelExtensionManager.installedExtensionsFlow.value.isNotEmpty() ||
            novelExtensionManager.availableExtensionsFlow.value.isNotEmpty()
        if (hasNovels == novelTabVisible) return
        novelTabVisible = hasNovels
        updatingTabs = true
        binding.contentTabs.getTabAt(TAB_NOVEL)?.view?.isVisible = hasNovels
        if (!hasNovels && currentTab == Tab.NOVEL) {
            currentTab = Tab.ANIME
            binding.contentTabs.selectTab(binding.contentTabs.getTabAt(TAB_ANIME))
        }
        updatingTabs = false
    }

    private fun updateSegmentLabels() {
        val installedCount = itemsFor(currentTab, installed = true).size
        val availableCount = itemsFor(currentTab, installed = false).size
        binding.segmentInstalled.text = getString(R.string.ext_mgr_installed_count, installedCount)
        binding.segmentAvailable.text =
            getString(R.string.ext_mgr_available_count, availableCount)
    }

    private fun styleSegments() {
        styleSegment(binding.segmentInstalled, showInstalled)
        styleSegment(binding.segmentAvailable, !showInstalled)
    }

    private fun styleSegment(button: MaterialButton, selected: Boolean) {
        val primary = themeColor(com.google.android.material.R.attr.colorPrimary)
        val onPrimary = themeColor(com.google.android.material.R.attr.colorOnPrimary)
        val onSurface = themeColor(com.google.android.material.R.attr.colorOnSurface)
        val outline = themeColor(com.google.android.material.R.attr.colorOutline)
        if (selected) {
            button.backgroundTintList = ColorStateList.valueOf(primary)
            button.setTextColor(onPrimary)
            button.iconTint = ColorStateList.valueOf(onPrimary)
            button.strokeWidth = 0
        } else {
            button.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            button.setTextColor(onSurface)
            button.iconTint = ColorStateList.valueOf(onSurface)
            button.strokeColor = ColorStateList.valueOf(outline)
            button.strokeWidth = (1 * resources.displayMetrics.density).toInt()
        }
    }

    private fun updateFilterLabels() {
        binding.engineFilterButton.text =
            engineFilter?.label ?: getString(R.string.ext_mgr_all_engines)
        binding.languageFilterButton.text =
            languageFilter?.uppercase() ?: getString(R.string.ext_mgr_all_languages)
    }

    private fun updateEmptyState() {
        binding.emptyTitle.setText(
            if (showInstalled) R.string.ext_mgr_empty_title else R.string.ext_mgr_empty_available_title
        )
        binding.emptyDescription.setText(
            if (showInstalled) R.string.ext_mgr_empty_desc else R.string.ext_mgr_empty_available_desc
        )
        val actionLabel = if (showInstalled) R.string.ext_mgr_get_catalog else R.string.ext_mgr_manage_repos
        binding.emptyActionButton.text = getString(actionLabel)
        binding.emptyActionButton.setIconResource(
            if (showInstalled) R.drawable.ic_round_search_sources_24 else R.drawable.ic_round_grid_view_24
        )
        binding.emptyActionButton.setOnClickListener {
            if (showInstalled) {
                binding.segmentGroup.check(R.id.segmentAvailable)
            } else {
                showRepositories()
            }
        }
    }

    private fun updateTabBadges() {
        Tab.entries.forEachIndexed { index, tab ->
            val layoutTab = binding.contentTabs.getTabAt(index) ?: return@forEachIndexed
            val badge = layoutTab.orCreateBadge
            val count = itemsFor(tab, showInstalled).size
            badge.number = count
            badge.isVisible = true
            if (index != TAB_NOVEL || novelTabVisible) {
                badge.backgroundColor =
                    themeColor(com.google.android.material.R.attr.colorSurfaceVariant)
                badge.badgeTextColor =
                    themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
            }
        }
    }

    // --------------------------------------------------------- filters

    private fun showEngineFilter() {
        val popup = PopupMenu(this, binding.engineFilterButton)
        popup.menu.add(0, MENU_ALL_ENGINES, 0, getString(R.string.ext_mgr_all_engines))
        ExtensionEngine.entries.forEachIndexed { index, engine ->
            popup.menu.add(0, MENU_ENGINE_BASE + index, index + 1, engine.label)
        }
        popup.setOnMenuItemClickListener { item ->
            engineFilter = if (item.itemId == MENU_ALL_ENGINES) {
                null
            } else {
                ExtensionEngine.entries.getOrNull(item.itemId - MENU_ENGINE_BASE)
            }
            rebuild()
            true
        }
        popup.show()
    }

    private fun showLanguageFilter() {
        val languages = itemsFor(currentTab, showInstalled)
            .map { it.language.ifBlank { "all" }.lowercase() }
            .distinct()
            .sortedWith(compareBy<String> { it != "all" }.thenBy { it })
        val popup = PopupMenu(this, binding.languageFilterButton)
        popup.menu.add(0, MENU_ALL_LANGUAGES, 0, getString(R.string.ext_mgr_all_languages))
        languages.forEachIndexed { index, language ->
            val title = if (language == "all") {
                getString(R.string.ext_mgr_all_languages_short)
            } else {
                LanguageMapper.getLanguageName(language).ifBlank { language.uppercase() }
            }
            popup.menu.add(0, MENU_LANGUAGE_BASE + index, index + 1, title)
        }
        popup.setOnMenuItemClickListener { item ->
            languageFilter = if (item.itemId == MENU_ALL_LANGUAGES) {
                null
            } else {
                languages.getOrNull(item.itemId - MENU_LANGUAGE_BASE)
            }
            rebuild()
            true
        }
        popup.show()
    }

    // ---------------------------------------------------------- actions

    private fun showQuickGuide() {
        ExtensionsQuickGuideBottomSheet.newInstance(
            onManageEngines = {
                ManageEnginesBottomSheet.newInstance { rebuild() }
                    .show(supportFragmentManager, "manage_engines")
            },
            onStartInteractiveGuide = { showRepositories() },
        ).show(supportFragmentManager, "extensions_guide")
    }

    private fun showRepositories() {
        ManageRepositoriesBottomSheet.newInstance {
            // A repository only matters for the catalog, so show it instead of leaving the
            // user on an unchanged "Installed" list after they pasted a URL.
            if (showInstalled) {
                binding.segmentGroup.check(R.id.segmentAvailable)
            }
            ensureCatalogLoaded(force = true)
            rebuild()
        }.show(supportFragmentManager, "manage_repositories")
    }

    /**
     * Loads the online catalog of the current tab. It also runs while "Installed" is shown so
     * update flags and counts are available, and [force] re-reads the repositories after they
     * changed (a repository added in the sheet must be reflected immediately).
     */
    private fun ensureCatalogLoaded(force: Boolean = false) {
        if (!::binding.isInitialized) return
        val tab = currentTab
        if (!force && catalogLoaded.contains(tab)) return
        if (catalogLoading.contains(tab)) {
            catalogReloadRequested = catalogReloadRequested || force
            return
        }
        catalogLoading.add(tab)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                when (tab) {
                    Tab.MANGA -> mangaExtensionManager.findAvailableExtensions()
                    Tab.NOVEL -> novelExtensionManager.findAvailableExtensions()
                    Tab.ANIME -> {
                        runCatching { CloudStreamRepositoryManager.refresh() }
                        val anime = runCatching { githubApi.findAnimeExtensions() }
                            .getOrDefault(emptyList())
                        animeAvailableExtensions.value = anime
                    }
                }
            }
            catalogLoading.remove(tab)
            catalogLoaded.add(tab)
            if (catalogReloadRequested) {
                catalogReloadRequested = false
                catalogLoaded.remove(tab)
                ensureCatalogLoaded(force = true)
            }
            rebuild()
        }
    }

    /**
     * Pins an anime source (Aniyomi extension or CloudStream plugin) as the default one.
     *
     * The Source screen tells the user that the pin sets the default streaming provider, and the
     * watch screen uses the first source for a show, so the pin has to reorder the anime source
     * list the same way [toggleMangaPin] reorders the manga one.
     */
    private fun toggleAnimePin(name: String) {
        val pinned = AnimeSources.pinnedAnimeSources
        val updated = if (pinned.contains(name)) pinned - name else pinned + name
        PrefManager.setVal(PrefName.AnimeSourcesOrder, updated)
        AnimeSources.pinnedAnimeSources = updated
        AnimeSources.refresh()
        rebuild()
    }

    private fun toggleMangaPin(name: String) {
        val pinned = MangaSources.pinnedMangaSources
        val updated = if (pinned.contains(name)) pinned - name else pinned + name
        PrefManager.setVal(PrefName.MangaSourcesOrder, updated)
        MangaSources.pinnedMangaSources = updated
        MangaSources.performReorderMangaSources()
        rebuild()
    }

    /**
     * Removes an Aniyomi anime extension.
     *
     * Extensions installed with the phone's package installer (the engine-off install path) are
     * normal apps, not files inside Kiroku, so the system uninstaller is opened for them. The ones
     * the runtime installed itself live in its private folder and are deleted there directly.
     */
    private fun removeAnime(source: ExtensionInfo) {
        confirmUninstall(source.name) {
            val packageName = source.packageName
            if (source.isShared && packageName != null) {
                awaitingPackageUninstall = true
                val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                val opened = runCatching { startActivity(intent) }.isSuccess
                if (!opened) {
                    awaitingPackageUninstall = false
                    snackString(getString(R.string.ext_mgr_uninstall_failed, source.name))
                }
            } else {
                lifecycleScope.launch {
                    ExtensionRuntime.uninstall(source)
                    snackString(getString(R.string.ext_mgr_removed, source.name))
                    rebuild()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from the system uninstaller: re-read what is still installed on the device.
        if (!awaitingPackageUninstall) return
        awaitingPackageUninstall = false
        lifecycleScope.launch {
            runCatching { ExtensionRuntime.refresh() }
            rebuild()
        }
    }

    private fun confirmUninstall(name: String, onConfirm: () -> Unit) {
        customAlertDialog()
            .setTitle(R.string.ext_mgr_uninstall_title)
            .setMessage(getString(R.string.ext_mgr_uninstall_desc, name))
            .setPosButton(R.string.ok) { onConfirm() }
            .setNegButton(R.string.cancel) { }
            .show()
    }

    private fun uninstallManga(extension: MangaExtension.Installed) {
        mangaExtensionManager.uninstallExtension(extension.pkgName)
        snackString(getString(R.string.ext_mgr_removed, extension.name))
        rebuild()
    }

    /**
     * Downloads an Aniyomi anime extension APK from its repository.
     *
     * The Tachiyomi / Aniyomi engine switch decides how it is installed:
     * - engine on: the APK goes to the in-app extension runtime, exactly as before this release,
     *   so the source is available inside Kiroku and no package installer is opened;
     * - engine off: the APK is downloaded and opened with the phone's package installer, so the
     *   extension is installed as a normal app on the device.
     */
    private fun installAnime(extension: AnimeExtension.Available) {
        snackString(getString(R.string.ext_mgr_installing, extension.name))
        val runtimeInstall = ExtensionRuntime.isEnabled
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val url = githubApi.getAnimeApkUrl(extension)
                    val bytes = networkService.client.newCall(
                        Request.Builder()
                            .url(url)
                            .header("User-Agent", USER_AGENT)
                            .build()
                    ).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        response.body.bytes()
                    }
                    if (bytes.isEmpty()) error("Empty download")
                    if (runtimeInstall) {
                        // Engine on: the runtime consumes its own copy and nothing reaches the
                        // package installer.
                        val runtimeCopy = File(cacheDir, "aniyomi-runtime.apk")
                        runtimeCopy.writeBytes(bytes)
                        try {
                            ExtensionRuntime.install(runtimeCopy)
                        } finally {
                            runtimeCopy.delete()
                        }
                        null
                    } else {
                        // Engine off: the APK has to stay on disk because the installer reads it
                        // after this method returns.
                        val apkDir = File(cacheDir, "aniyomi-install").apply { mkdirs() }
                        apkDir.listFiles()?.forEach { it.delete() }
                        File(apkDir, "aniyomi-${extension.pkgName}.apk").apply { writeBytes(bytes) }
                    }
                }
            }
            var installerOpened = false
            result.onSuccess { apk ->
                if (apk != null) installerOpened = launchPackageInstaller(apk)
            }
            val failed = result.isFailure ||
                (runtimeInstall && ExtensionRuntime.message.value != null) ||
                (!runtimeInstall && result.getOrNull() != null && !installerOpened)
            snackString(
                getString(
                    if (failed) R.string.ext_mgr_install_failed else R.string.ext_mgr_installed_ok,
                    extension.name,
                )
            )
            rebuild()
        }
    }

    /**
     * Hands a downloaded APK to the phone's package manager: the same "Install this app?" dialog
     * Android shows for a browser download. Returns false when no installer is available.
     */
    private fun launchPackageInstaller(apk: File): Boolean =
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            true
        }.onFailure {
            Logger.log("Extensions: could not open the package installer: ${it.message}")
        }.getOrDefault(false)

    private fun installManga(extension: MangaExtension.Available) {
        snackString(getString(R.string.ext_mgr_installing, extension.name))
        mangaExtensionManager.installExtension(extension)
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { },
                { snackString(getString(R.string.ext_mgr_install_failed, extension.name)) },
                {
                    snackString(getString(R.string.ext_mgr_installed_ok, extension.name))
                    rebuild()
                },
            )
    }

    private fun uninstallNovel(extension: ani.dantotsu.parsers.novel.NovelExtension.Installed) {
        novelExtensionManager.uninstallExtension(extension.pkgName)
        snackString(getString(R.string.ext_mgr_removed, extension.name))
        rebuild()
    }

    private fun installNovel(extension: ani.dantotsu.parsers.novel.NovelExtension.Available) {
        snackString(getString(R.string.ext_mgr_installing, extension.name))
        novelExtensionManager.installExtension(extension)
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { },
                { snackString(getString(R.string.ext_mgr_install_failed, extension.name)) },
                {
                    snackString(getString(R.string.ext_mgr_installed_ok, extension.name))
                    rebuild()
                },
            )
    }

    private fun openMangaPreferences(extension: MangaExtension.Installed) {
        val configurable = extension.sources.filterIsInstance<ConfigurableSource>()
        if (configurable.isEmpty()) {
            snackString(getString(R.string.ext_mgr_no_settings))
            return
        }
        if (configurable.size == 1) {
            showSourcePreferences(configurable.first())
            return
        }
        val names = configurable.map { getLanguageName(it.lang) }.toTypedArray()
        customAlertDialog().apply {
            setTitle(R.string.ext_mgr_sources)
            singleChoiceItems(names, 0) { index ->
                showSourcePreferences(configurable[index])
            }
            show()
        }
    }

    private fun showSourcePreferences(source: ConfigurableSource) {
        binding.fragmentContainer.isVisible = true
        binding.contentRoot.isVisible = false
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.slide_up, R.anim.slide_down)
            .replace(
                R.id.fragmentContainer,
                MangaSourcePreferencesFragment().getInstance(source.id) {
                    binding.fragmentContainer.isVisible = false
                    binding.contentRoot.isVisible = true
                },
            )
            .addToBackStack(null)
            .commit()
    }

    // ---------------------------------------------------------- helpers

    private fun themeColor(attr: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            ContextCompat.getColor(this, value.resourceId)
        } else {
            value.data
        }
    }

    private fun View.showKeyboard() {
        ViewCompat.getWindowInsetsController(this)?.show(android.view.WindowInsets.Type.ime())
    }

    private fun View.hideKeyboard() {
        ViewCompat.getWindowInsetsController(this)?.hide(android.view.WindowInsets.Type.ime())
        clearFocus()
    }

    private companion object {
        const val TAB_ANIME = 0
        const val TAB_NOVEL = 2
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/112.0.0.0 Mobile Safari/537.36"

        const val MENU_ALL_ENGINES = 100
        const val MENU_ENGINE_BASE = 1000
        const val MENU_ALL_LANGUAGES = 200
        const val MENU_LANGUAGE_BASE = 2000
    }
}

/** Implemented by the legacy extension fragments that used the old tabbed screen. */
interface SearchQueryHandler {
    fun updateContentBasedOnQuery(query: String?)
    fun notifyDataChanged()
}
