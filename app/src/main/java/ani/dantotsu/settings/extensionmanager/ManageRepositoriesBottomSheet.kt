package ani.dantotsu.settings.extensionmanager

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudStreamRepositoryManager
import ani.dantotsu.copyToClipboard
import ani.dantotsu.databinding.BottomSheetManageRepositoriesBinding
import ani.dantotsu.databinding.ItemManagedRepositoryBinding
import ani.dantotsu.media.MediaType
import ani.dantotsu.runtime.KotatsuRuntime
import ani.dantotsu.settings.addRepositoryRefresh
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.snackString
import com.google.android.material.button.MaterialButton
import eu.kanade.tachiyomi.extension.api.ExtensionGithubApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Manage Repositories" sheet.
 *
 * Each engine keeps its own repositories:
 * - Tachiyomi / Aniyomi stores them in the anime or manga repository preferences.
 * - CloudStream stores them in [CloudStreamRepositoryManager].
 * The remaining engines do not expose a repository index yet, so the sheet says so
 * instead of silently dropping the URL.
 */
class ManageRepositoriesBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetManageRepositoriesBinding? = null
    private val binding get() = _binding!!
    private var onRepositoryChanged: (() -> Unit)? = null

    private val engineButtons = mutableMapOf<Int, ExtensionEngine>()
    private var selectedEngine: ExtensionEngine = ExtensionEngine.TACHIYOMI
    private var repositoryAdapter: RepositoryAdapter? = null

    private val selectedType: MediaType
        get() = if (binding.repoTypeGroup.checkedButtonId == R.id.repoTypeManga) {
            MediaType.MANGA
        } else {
            MediaType.ANIME
        }

    /**
     * Kotatsu has no repository index, but its parsers are single jars: the same input accepts a
     * direct parser URL and the list below shows the parsers that are installed.
     */
    private val engineSupportsRepositories: Boolean
        get() = selectedEngine == ExtensionEngine.TACHIYOMI ||
            selectedEngine == ExtensionEngine.CLOUDSTREAM ||
            selectedEngine == ExtensionEngine.KOTATSU

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetManageRepositoriesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.closeReposButton.setOnClickListener { dismiss() }
        setupEngineChips()
        setupRepositoryType()
        setupInput()
        setupRepositoryList()
        updateEngineState()
    }

    private fun setupEngineChips() {
        val density = resources.displayMetrics.density
        ExtensionEngine.entries.forEach { engine ->
            val button = MaterialButton(
                requireContext(),
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle,
            ).apply {
                id = View.generateViewId()
                text = engine.label
                isAllCaps = false
                textSize = 13f
                cornerRadius = (12 * density).toInt()
                minWidth = 0
                minimumWidth = 0
                setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
            }
            val params = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (44 * density).toInt(),
            ).apply { marginEnd = (8 * density).toInt() }
            binding.repoEngineGroup.addView(button, params)
            engineButtons[button.id] = engine
        }

        val initial = engineButtons.entries
            .firstOrNull { it.value == selectedEngine }
            ?.key
        if (initial != null) binding.repoEngineGroup.check(initial)

        binding.repoEngineGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            engineButtons[checkedId]?.let { engine ->
                selectedEngine = engine
                updateEngineState()
            }
        }
    }

    private fun setupRepositoryType() {
        binding.repoTypeGroup.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) {
                updateEngineState()
            }
        }
    }

    private fun setupInput() {
        binding.repositoryInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                addRepository()
                true
            } else {
                false
            }
        }
        val clipboard = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip?.let { primary ->
            if (primary.itemCount > 0) {
                primary.getItemAt(0).coerceToText(requireContext())?.toString()?.trim()
            } else {
                null
            }
        }
        if (!clip.isNullOrBlank() && (clip.startsWith("http://") || clip.startsWith("https://"))) {
            binding.clipboardRow.isVisible = true
            binding.clipboardText.text = getString(R.string.ext_mgr_paste) + ": " + clip
            binding.clipboardRow.setOnClickListener {
                binding.repositoryInput.setText(clip)
                binding.repositoryInput.setSelection(clip.length)
            }
        } else {
            binding.clipboardRow.isVisible = false
        }

        binding.addRepositoryButton.setOnClickListener { addRepository() }
    }

    private fun setupRepositoryList() {
        repositoryAdapter = RepositoryAdapter()
        binding.repositoryList.layoutManager = LinearLayoutManager(requireContext())
        binding.repositoryList.adapter = repositoryAdapter
    }

    private fun updateEngineState() {
        val supported = engineSupportsRepositories
        binding.addRepositoryButton.isEnabled = supported
        binding.addRepositoryButton.text =
            getString(R.string.ext_mgr_add_repository, selectedEngine.label)
        binding.repositorySupportNote.isVisible = !supported
        binding.repositoryInputLayout.isEnabled = supported
        binding.repositoryInput.isEnabled = supported
        refreshRepositoryList()
    }

    private fun repositoriesForSelection(): List<String> = when (selectedEngine) {
        ExtensionEngine.TACHIYOMI -> {
            val pref = if (selectedType == MediaType.MANGA) {
                PrefName.MangaExtensionRepos
            } else {
                PrefName.AnimeExtensionRepos
            }
            PrefManager.getVal<Set<String>>(pref).toList()
        }

        ExtensionEngine.CLOUDSTREAM -> CloudStreamRepositoryManager.repositories.toList()
        // Installed Kotatsu parsers, listed the same way so they can be removed from here.
        ExtensionEngine.KOTATSU -> KotatsuRuntime.sources.value.map { it.name }
        else -> emptyList()
    }

    private fun refreshRepositoryList() {
        val repositories = repositoriesForSelection()
        repositoryAdapter?.submit(repositories)
        binding.repositoryList.isVisible = repositories.isNotEmpty()
        binding.repositoryEmptyState.isVisible = repositories.isEmpty()
    }

    private fun addRepository() {
        if (!engineSupportsRepositories) return
        val input = binding.repositoryInput.text?.toString()?.trim().orEmpty()
        if (input.isBlank()) {
            binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_invalid)
            return
        }
        binding.repositoryInputLayout.error = null

        if (selectedEngine == ExtensionEngine.KOTATSU) {
            if (!input.startsWith("http://") && !input.startsWith("https://")) {
                binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_invalid)
                return
            }
            viewLifecycleOwner.lifecycleScope.launch {
                binding.addRepositoryButton.isEnabled = false
                val result = runCatching { KotatsuRuntime.install(input) }
                binding.addRepositoryButton.isEnabled = true
                val added = result.getOrNull()
                if (added.isNullOrEmpty()) {
                    binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_empty)
                    return@launch
                }
                binding.repositoryInput.setText("")
                refreshRepositoryList()
                snackString(getString(R.string.ext_mgr_repository_added))
                onRepositoryChanged?.invoke()
            }
            return
        }

        if (selectedEngine == ExtensionEngine.CLOUDSTREAM) {
            val candidate = CloudStreamRepositoryManager.normalizeRepositoryUrl(input)
            if (!candidate.startsWith("http://") && !candidate.startsWith("https://")) {
                binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_invalid)
                return
            }
            viewLifecycleOwner.lifecycleScope.launch {
                binding.addRepositoryButton.isEnabled = false
                // Resolves the branch and index file, and only stores a repository that
                // actually lists CloudStream plugins.
                val added = CloudStreamRepositoryManager.addRepository(input)
                binding.addRepositoryButton.isEnabled = true
                if (!added) {
                    binding.repositoryInputLayout.error =
                        getString(R.string.ext_mgr_repository_empty)
                    return@launch
                }
                binding.repositoryInput.setText("")
                refreshRepositoryList()
                snackString(getString(R.string.ext_mgr_repository_added))
                onRepositoryChanged?.invoke()
            }
            return
        }

        val normalized = normalizeAniyomiRepository(input)
        if (normalized == null) {
            binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_invalid)
            return
        }
        val mediaType = selectedType
        viewLifecycleOwner.lifecycleScope.launch {
            binding.addRepositoryButton.isEnabled = false
            val valid = withContext(Dispatchers.IO) {
                runCatching { ExtensionGithubApi().hasCompatibleExtensions(normalized, mediaType) }
                    .getOrDefault(false)
            }
            binding.addRepositoryButton.isEnabled = true
            if (!valid) {
                binding.repositoryInputLayout.error = getString(R.string.ext_mgr_repository_empty)
                return@launch
            }
            val pref = if (mediaType == MediaType.MANGA) {
                PrefName.MangaExtensionRepos
            } else {
                PrefName.AnimeExtensionRepos
            }
            PrefManager.setVal(pref, PrefManager.getVal<Set<String>>(pref) + normalized)
            binding.repositoryInput.setText("")
            refreshRepositoryList()
            snackString(getString(R.string.ext_mgr_repository_added))
            onRepositoryChanged?.invoke()
            addRepositoryRefresh(mediaType)
        }
    }

    private fun removeRepository(url: String) {
        when (selectedEngine) {
            ExtensionEngine.TACHIYOMI -> {
                val pref = if (selectedType == MediaType.MANGA) {
                    PrefName.MangaExtensionRepos
                } else {
                    PrefName.AnimeExtensionRepos
                }
                PrefManager.setVal(pref, PrefManager.getVal<Set<String>>(pref) - url)
                addRepositoryRefresh(selectedType)
            }

            ExtensionEngine.CLOUDSTREAM -> viewLifecycleOwner.lifecycleScope.launch {
                CloudStreamRepositoryManager.removeRepository(url)
            }

            ExtensionEngine.KOTATSU -> viewLifecycleOwner.lifecycleScope.launch {
                val source = KotatsuRuntime.sources.value.firstOrNull { it.name == url }
                if (source != null && KotatsuRuntime.uninstall(source)) {
                    refreshRepositoryList()
                }
            }

            else -> Unit
        }
        refreshRepositoryList()
        snackString(getString(R.string.ext_mgr_repository_removed))
        onRepositoryChanged?.invoke()
    }

    /**
     * Normalizes an Aniyomi/Tachiyomi repository into a base URL. The index file and the branch
     * are resolved by [ExtensionGithubApi], so a GitHub repository page is accepted as well.
     */
    private fun normalizeAniyomiRepository(input: String): String? {
        var value = input.trim()
        if (value.isEmpty()) return null
        value = value.replace("www.github.com/", "github.com/")
        if (value.startsWith("github.com/") || value.startsWith("raw.githubusercontent.com/")) {
            value = "https://$value"
        }
        value = value.replace("https://github.com/", "https://raw.githubusercontent.com/")
            .replace("http://github.com/", "https://raw.githubusercontent.com/")
            .replace("github.com", "raw.githubusercontent.com")
            .replace("/blob/", "/")
            .replace("/raw/", "/")
            .replace("/refs/heads/", "/")
            .trimEnd('/')
        if (!value.startsWith("http://") && !value.startsWith("https://")) {
            val parts = value.split("/").filter { it.isNotBlank() }
            if (parts.size !in 2..3) return null
            val branch = parts.getOrNull(2) ?: "repo"
            return "https://raw.githubusercontent.com/${parts[0]}/${parts[1]}/$branch"
        }
        return value
    }

    private inner class RepositoryAdapter : RecyclerView.Adapter<RepositoryHolder>() {

        private var repositories: List<String> = emptyList()

        fun submit(newRepositories: List<String>) {
            repositories = newRepositories
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RepositoryHolder =
            RepositoryHolder(
                ItemManagedRepositoryBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )

        override fun getItemCount(): Int = repositories.size

        override fun onBindViewHolder(holder: RepositoryHolder, position: Int) {
            holder.bind(repositories[position])
        }
    }

    private inner class RepositoryHolder(
        private val binding: ItemManagedRepositoryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(url: String) {
            binding.repoUrl.text = url
                .removePrefix("https://raw.githubusercontent.com/")
                .removeSuffix("/index.min.json")
                .removeSuffix("/plugins.json")
                .removeSuffix("/plugins.min.json")
                .removeSuffix("/index.pb")
                .ifBlank { url }
            binding.repoDelete.setOnClickListener { removeRepository(url) }
            binding.repoCopy.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                copyToClipboard(url, true)
                snackString(getString(R.string.ext_mgr_repository_copied))
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun newInstance(onRepositoryChanged: () -> Unit): ManageRepositoriesBottomSheet =
            ManageRepositoriesBottomSheet().apply {
                this.onRepositoryChanged = onRepositoryChanged
            }
    }
}
