package ani.dantotsu.media.anime

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudStreamExtensionManager
import ani.dantotsu.cloudstream.CloudStreamRuntime
import ani.dantotsu.cloudstream.CloudStreamSourceAdapter
import ani.dantotsu.databinding.BottomSheetSourceSelectorBinding
import ani.dantotsu.databinding.ItemSourceChoiceBinding
import ani.dantotsu.parsers.AnimeParser
import ani.dantotsu.parsers.AnimeSources
import ani.dantotsu.parsers.BridgeAnimeParser
import ani.dantotsu.parsers.OfflineAnimeParser
import ani.dantotsu.settings.extensionmanager.ExtensionEngine
import com.bumptech.glide.Glide
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Source picker for the episode list.
 *
 * The sources come from several engines (Aniyomi extensions through the runtime, CloudStream
 * plugins and the built-in parsers), so the sheet groups them behind engine chips and a search
 * field instead of the flat dropdown that used to hide everything past the first few entries.
 *
 * The list is read from [AnimeSources] after making sure the CloudStream runtime has loaded its
 * plugins, which is what makes CloudStream providers appear here at all.
 */
class SourceSelectorBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetSourceSelectorBinding? = null
    private val binding get() = _binding!!

    private var onSelected: ((Int) -> Unit)? = null
    private var selectedIndex: Int = -1
    private var showNsfw: Boolean = false
    private var engineFilter: String? = null
    private var searchQuery: String = ""

    private var entries: List<SourceEntry> = emptyList()

    /** True when CloudStream plugins exist but the runtime could not register a provider. */
    private var cloudStreamFailed: Boolean = false
    private val adapter = SourceAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetSourceSelectorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        // Keeps the sheet at the height of the reference design instead of covering the player.
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * SHEET_HEIGHT_RATIO).toInt(),
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.sourceList.layoutManager = LinearLayoutManager(requireContext())
        binding.sourceList.adapter = adapter

        binding.sourceSearch.doAfterTextChanged { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            render()
        }
        binding.sourceEngineGroup.setOnCheckedStateChangeListener { group, _ ->
            val chip = group.findViewById<Chip>(group.checkedChipId)
            engineFilter = chip?.text?.toString()
            render()
        }

        loadSources()
    }

    private fun loadSources() {
        viewLifecycleOwner.lifecycleScope.launch {
            binding.sourceProgress.isVisible = true
            entries = withContext(Dispatchers.IO) {
                // CloudStream providers only exist once the runtime has loaded the plugins, and a
                // repository change rebuilds the shared source list, so both are refreshed here.
                runCatching { CloudStreamRuntime.ensureLoaded() }
                runCatching { AnimeSources.refresh() }
                cloudStreamFailed = runCatching {
                    CloudStreamExtensionManager.installed.value.isNotEmpty() &&
                        CloudStreamRuntime.providers.value.isEmpty()
                }.getOrDefault(false)
                readEntries()
            }
            binding.sourceProgress.isVisible = false
            setupEngineChips()
            render()
        }
    }

    private fun readEntries(): List<SourceEntry> {
        val sources = AnimeSources.list
        return sources.mapIndexedNotNull { index, source ->
            val parser = runCatching { source.get.value }.getOrNull() as? AnimeParser
                ?: return@mapIndexedNotNull null
            if (parser.isNSFW && !showNsfw) return@mapIndexedNotNull null
            val engine = when (parser) {
                is CloudStreamSourceAdapter -> ENGINE_CLOUDSTREAM
                is BridgeAnimeParser -> ENGINE_ANIYOMI
                is OfflineAnimeParser -> ENGINE_DOWNLOADED
                else -> ENGINE_BUILT_IN
            }
            val iconUrl = when (parser) {
                is CloudStreamSourceAdapter -> parser.iconUrl
                is BridgeAnimeParser -> parser.iconUrl
                else -> null
            }
            SourceEntry(
                index = index,
                name = source.name.ifBlank { parser.name },
                language = parser.language.ifBlank { "all" }.uppercase(Locale.ROOT),
                engine = engine,
                icon = parser.icon,
                iconUrl = iconUrl,
            )
        }
    }

    private fun setupEngineChips() {
        val group = binding.sourceEngineGroup
        group.removeAllViews()
        // Every engine the app can execute keeps its chip even when nothing is installed for it,
        // so a missing CloudStream plugin is visible here instead of the backend quietly
        // disappearing from the picker.
        val engines = (BASE_ENGINES + entries.map { it.engine }).distinct()
        binding.sourceEngineScroll.isVisible = true
        binding.sourceEngineScroll.isHorizontalScrollBarEnabled = false

        val current = entries.firstOrNull { it.index == selectedIndex }?.engine
            ?: engineFilter?.takeIf { it in engines }
            ?: engines.firstOrNull()
        engineFilter = current
        if (current == null) return

        val density = resources.displayMetrics.density
        val outline = MaterialColors.getColor(group, com.google.android.material.R.attr.colorOutline)
        val primary = MaterialColors.getColor(group, com.google.android.material.R.attr.colorPrimary)
        val onPrimary = MaterialColors.getColor(group, com.google.android.material.R.attr.colorOnPrimary)
        val onSurface = MaterialColors.getColor(group, com.google.android.material.R.attr.colorOnSurface)

        engines.forEach { engine ->
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                text = engine
                isCheckable = true
                isChecked = engine == current
                isCheckedIconVisible = false
                textSize = 13f
                chipCornerRadius = 22 * density
                chipStrokeWidth = density
                chipStrokeColor = ColorStateList.valueOf(outline)
                chipBackgroundColor = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(primary, Color.TRANSPARENT),
                )
                setTextColor(
                    ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(onPrimary, onSurface),
                    )
                )
                setEnsureMinTouchTargetSize(false)
                minHeight = (40 * density).toInt()
                chipMinHeight = 40 * density
                setPadding((14 * density).toInt(), 0, (14 * density).toInt(), 0)
            }
            group.addView(chip)
        }
    }

    private fun render() {
        if (_binding == null) return
        val visible = entries
            .filter { engineFilter == null || it.engine == engineFilter }
            .filter { searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true) }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        adapter.submit(visible)
        binding.sourceList.isVisible = visible.isNotEmpty()
        binding.sourceEmpty.isVisible = visible.isEmpty()
        if (visible.isEmpty()) binding.sourceEmpty.text = emptyMessage()
    }

    /** Empty-state text that names the missing extension instead of a blank list. */
    private fun emptyMessage(): String = when {
        searchQuery.isNotBlank() -> getString(R.string.source_selector_empty_search)
        engineFilter == ENGINE_CLOUDSTREAM && cloudStreamFailed -> {
            // Name the load error so an installed-but-unloadable plugin can be reported/fixed.
            val reason = CloudStreamRuntime.errors.value.values.firstOrNull()
            if (reason.isNullOrBlank()) {
                getString(R.string.source_selector_cloudstream_failed)
            } else {
                getString(R.string.source_selector_cloudstream_failed_reason, reason)
            }
        }

        engineFilter == ENGINE_CLOUDSTREAM -> getString(R.string.source_selector_empty_cloudstream)
        engineFilter == ENGINE_ANIYOMI -> getString(R.string.source_selector_empty_aniyomi)
        engineFilter == ENGINE_DOWNLOADED -> getString(R.string.source_selector_empty_downloaded)
        engineFilter == ENGINE_KOTATSU -> getString(R.string.source_selector_kotatsu_manga_only)
        // Mangayomi, Sora and Kotatsu are listed like in the Sources screen, but Kiroku has no
        // anime runtime for them, so say that instead of showing a blank tab.
        engineFilter != null -> getString(
            R.string.source_selector_engine_unsupported,
            engineFilter,
        )

        else -> getString(R.string.source_selector_empty)
    }

    private inner class SourceAdapter : RecyclerView.Adapter<SourceHolder>() {

        private var items: List<SourceEntry> = emptyList()

        fun submit(newItems: List<SourceEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceHolder =
            SourceHolder(
                ItemSourceChoiceBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false,
                )
            )

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: SourceHolder, position: Int) {
            holder.bind(items[position])
        }
    }

    private inner class SourceHolder(
        private val binding: ItemSourceChoiceBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: SourceEntry) {
            binding.sourceName.text = entry.name
            binding.sourceLanguage.text = entry.language
            binding.sourceSelected.isVisible = entry.index == selectedIndex

            binding.sourceIcon.imageTintList = null
            when {
                entry.icon != null -> binding.sourceIcon.setImageDrawable(entry.icon)
                !entry.iconUrl.isNullOrBlank() -> Glide.with(binding.sourceIcon)
                    .load(entry.iconUrl)
                    .placeholder(R.drawable.ic_extension)
                    .error(R.drawable.ic_extension)
                    .into(binding.sourceIcon)

                else -> {
                    binding.sourceIcon.setImageResource(R.drawable.ic_extension)
                    binding.sourceIcon.imageTintList = ColorStateList.valueOf(
                        MaterialColors.getColor(
                            binding.sourceIcon,
                            com.google.android.material.R.attr.colorOnSurfaceVariant,
                        )
                    )
                }
            }

            binding.root.setOnClickListener {
                selectedIndex = entry.index
                onSelected?.invoke(entry.index)
                dismiss()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private data class SourceEntry(
        val index: Int,
        val name: String,
        val language: String,
        val engine: String,
        val icon: Drawable?,
        val iconUrl: String?,
    )

    companion object {
        private const val SHEET_HEIGHT_RATIO = 0.78f

        private const val ENGINE_ANIYOMI = "Aniyomi"
        private const val ENGINE_CLOUDSTREAM = "CloudStream"
        private const val ENGINE_BUILT_IN = "Built-in"
        private const val ENGINE_DOWNLOADED = "Downloaded"
        private val ENGINE_KOTATSU = ExtensionEngine.KOTATSU.label

        /**
         * Every backend the app lists, in the order of the reference sheet. The extension engines
         * come from [ExtensionEngine] so this stays in step with the Sources screen.
         */
        private val BASE_ENGINES = listOf(
            ExtensionEngine.MANGAYOMI.label,
            ExtensionEngine.SORA.label,
            ENGINE_ANIYOMI,
            ENGINE_CLOUDSTREAM,
            ExtensionEngine.KOTATSU.label,
            ENGINE_DOWNLOADED,
        )

        fun newInstance(
            selectedIndex: Int,
            showNsfw: Boolean,
            onSelected: (Int) -> Unit,
        ): SourceSelectorBottomSheet = SourceSelectorBottomSheet().apply {
            this.selectedIndex = selectedIndex
            this.showNsfw = showNsfw
            this.onSelected = onSelected
        }
    }
}
