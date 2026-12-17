package ani.dantotsu.settings

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudstreamExtensionManager
import ani.dantotsu.cloudstream.ExtensionPlatform
import ani.dantotsu.databinding.ActivityExtensionsBinding
import ani.dantotsu.initActivity
import ani.dantotsu.media.MediaType
import ani.dantotsu.navBarHeight
import ani.dantotsu.others.AndroidBug5497Workaround
import ani.dantotsu.others.LanguageMapper
import ani.dantotsu.parsers.ParserTestActivity
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.statusBarHeight
import ani.dantotsu.themes.ThemeManager
import ani.dantotsu.util.customAlertDialog
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import java.util.Locale

class ExtensionsActivity : AppCompatActivity() {
    lateinit var binding: ActivityExtensionsBinding

    private var platform: ExtensionPlatform = ExtensionPlatform.ANIYOMI
    private var aniyomiAdapter: FragmentStateAdapter? = null
    private var cloudstreamAdapter: FragmentStateAdapter? = null
    private var tabMediator: TabLayoutMediator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ThemeManager(this).applyTheme()
        binding = ActivityExtensionsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        initActivity(this)
        binding.extensionsBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        AndroidBug5497Workaround.assistActivity(this) {
            if (it) {
                binding.searchView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = statusBarHeight
                }
            } else {
                binding.searchView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = statusBarHeight + navBarHeight
                }
            }
        }

        binding.searchView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = statusBarHeight + navBarHeight
        }

        CloudstreamExtensionManager.init(this)
        platform = ExtensionPlatform.fromId(
            PrefManager.getVal<String>(PrefName.ExtensionPlatform),
        )

        supportFragmentManager.addOnBackStackChangedListener {
            val hasPrefFragment = supportFragmentManager.findFragmentById(R.id.fragmentExtensionsContainer) != null
            findViewById<ViewPager2>(R.id.viewPager).isVisible = !hasPrefFragment
            findViewById<TabLayout>(R.id.tabLayout).isVisible = !hasPrefFragment
            findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.searchView).isVisible = !hasPrefFragment
            binding.languageselect.isVisible = !hasPrefFragment
            binding.extensionsPlatformLogo.isVisible = !hasPrefFragment
            findViewById<android.widget.FrameLayout>(R.id.fragmentExtensionsContainer).isGone = !hasPrefFragment
            if (!hasPrefFragment) {
                findViewById<android.widget.TextView>(R.id.extensions).text = getString(R.string.extensions)
            }
        }

        binding.testButton.setOnClickListener {
            ContextCompat.startActivity(
                this,
                Intent(this, ParserTestActivity::class.java),
                null
            )
        }

        val tabLayout = findViewById<TabLayout>(R.id.tabLayout)
        val viewPager = findViewById<ViewPager2>(R.id.viewPager)
        viewPager.offscreenPageLimit = 1

        aniyomiAdapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = 6

            override fun createFragment(position: Int): Fragment {
                return when (position) {
                    0 -> InstalledAnimeExtensionsFragment()
                    1 -> AnimeExtensionsFragment()
                    2 -> InstalledMangaExtensionsFragment()
                    3 -> MangaExtensionsFragment()
                    4 -> InstalledNovelExtensionsFragment()
                    5 -> NovelExtensionsFragment()
                    else -> AnimeExtensionsFragment()
                }
            }
        }
        cloudstreamAdapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = 2

            override fun createFragment(position: Int): Fragment =
                if (position == 0) CloudstreamInstalledFragment() else CloudstreamExtensionsFragment()
        }

        viewPager.adapter =
            if (platform == ExtensionPlatform.CLOUDSTREAM) cloudstreamAdapter else aniyomiAdapter

        val searchView: AutoCompleteTextView = findViewById(R.id.searchViewText)

        tabLayout.addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    searchView.setText("")
                    searchView.clearFocus()
                    tabLayout.clearFocus()
                    if (tab.text?.contains("Installed") == true) binding.languageselect.visibility =
                        View.GONE
                    else binding.languageselect.visibility = View.VISIBLE
                    viewPager.updateLayoutParams<ViewGroup.LayoutParams> {
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                    }

                    if (platform == ExtensionPlatform.CLOUDSTREAM) {
                        binding.openSettingsButton.setOnClickListener {
                            CloudstreamRepositoriesBottomSheet()
                                .show(supportFragmentManager, "cloudstream_repos")
                        }
                    } else {
                        if (tab.text?.contains("Anime") == true) {
                            generateRepositoryButton(MediaType.ANIME)
                        }
                        if (tab.text?.contains("Manga") == true) {
                            generateRepositoryButton(MediaType.MANGA)
                        }
                        if (tab.text?.contains("Novels") == true) {
                            generateRepositoryButton(MediaType.NOVEL)
                        }
                    }
                }

                override fun onTabUnselected(tab: TabLayout.Tab) {
                    viewPager.updateLayoutParams<ViewGroup.LayoutParams> {
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                    }
                    tabLayout.clearFocus()
                }

                override fun onTabReselected(tab: TabLayout.Tab) {
                    viewPager.updateLayoutParams<ViewGroup.LayoutParams> {
                        height = ViewGroup.LayoutParams.MATCH_PARENT
                    }
                }
            }
        )

        attachTabs(viewPager, tabLayout)
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (platform == ExtensionPlatform.CLOUDSTREAM) {
                    binding.openSettingsButton.setOnClickListener {
                        CloudstreamRepositoriesBottomSheet()
                            .show(supportFragmentManager, "cloudstream_repos")
                    }
                }
            }
        })

        searchView.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val currentFragment =
                    supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
                if (currentFragment is SearchQueryHandler) {
                    currentFragment.updateContentBasedOnQuery(s?.toString()?.trim())
                }
            }
        })

        initActivity(this)
        binding.languageselect.setOnClickListener {
            val languageOptions =
                LanguageMapper.Companion.Language.entries.map { entry ->
                    entry.name.lowercase().replace("_", " ")
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                }.toTypedArray()
            val listOrder: String = PrefManager.getVal(PrefName.LangSort)
            val index = LanguageMapper.Companion.Language.entries.toTypedArray()
                .indexOfFirst { it.code == listOrder }
            customAlertDialog().apply {
                setTitle("Language")
                singleChoiceItems(languageOptions, index) { selected ->
                    PrefManager.setVal(
                        PrefName.LangSort,
                        LanguageMapper.Companion.Language.entries[selected].code
                    )
                    val currentFragment =
                        supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
                    if (currentFragment is SearchQueryHandler) {
                        currentFragment.notifyDataChanged()
                    }
                }
                show()
            }
        }
        binding.settingsContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            topMargin = statusBarHeight
            bottomMargin = navBarHeight
        }

        binding.extensionsPlatformLogo.setOnClickListener {
            ExtensionPlatformPicker.show(this, platform) { picked -> switchPlatform(picked) }
        }

        updatePlatformLogo()
        if (platform == ExtensionPlatform.CLOUDSTREAM) {
            binding.openSettingsButton.setOnClickListener {
                CloudstreamRepositoriesBottomSheet()
                    .show(supportFragmentManager, "cloudstream_repos")
            }
        }
    }

    private fun attachTabs(viewPager: ViewPager2, tabLayout: TabLayout) {
        tabMediator?.detach()
        tabMediator = TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = tabLabel(position)
        }.also { it.attach() }
    }

    private fun tabLabel(position: Int): String? =
        if (platform == ExtensionPlatform.CLOUDSTREAM) {
            when (position) {
                0 -> "Installed"
                1 -> "Available"
                else -> null
            }
        } else {
            when (position) {
                0 -> "Installed Anime"
                1 -> "Available Anime"
                2 -> "Installed Manga"
                3 -> "Available Manga"
                4 -> "Installed Novels"
                5 -> "Available Novels"
                else -> null
            }
        }

    private fun updatePlatformLogo() {
        val cloud = platform == ExtensionPlatform.CLOUDSTREAM
        binding.extensionsPlatformLogo.setImageResource(
            if (cloud) R.drawable.ic_platform_cloudstream else R.drawable.ic_platform_aniyomi
        )
    }

    private fun switchPlatform(picked: ExtensionPlatform) {
        if (picked == platform) return
        platform = picked
        PrefManager.setVal(PrefName.ExtensionPlatform, picked.id)
        val viewPager = binding.viewPager
        viewPager.adapter =
            if (platform == ExtensionPlatform.CLOUDSTREAM) cloudstreamAdapter else aniyomiAdapter
        attachTabs(viewPager, binding.tabLayout)
        updatePlatformLogo()
        binding.languageselect.isVisible = !(binding.tabLayout.getTabAt(0)?.text?.contains("Installed") == true)
        if (platform == ExtensionPlatform.CLOUDSTREAM) {
            binding.openSettingsButton.setOnClickListener {
                CloudstreamRepositoriesBottomSheet()
                    .show(supportFragmentManager, "cloudstream_repos")
            }
        }
        viewPager.setCurrentItem(0, false)
    }

    private fun generateRepositoryButton(type: MediaType) {
        binding.openSettingsButton.setOnClickListener {
            val repos: Set<String> = when (type) {
                MediaType.ANIME -> {
                    PrefManager.getVal(PrefName.AnimeExtensionRepos)
                }

                MediaType.MANGA -> {
                    PrefManager.getVal(PrefName.MangaExtensionRepos)
                }

                MediaType.NOVEL -> {
                    PrefManager.getVal(PrefName.NovelExtensionRepos)
                }
            }
            AddRepositoryBottomSheet.newInstance(
                type,
                repos.toList(),
                AddRepositoryBottomSheet::addRepo,
                AddRepositoryBottomSheet::removeRepo

            ).show(supportFragmentManager, "add_repo")
        }
    }
}

interface SearchQueryHandler {
    fun updateContentBasedOnQuery(query: String?)
    fun notifyDataChanged()
}
