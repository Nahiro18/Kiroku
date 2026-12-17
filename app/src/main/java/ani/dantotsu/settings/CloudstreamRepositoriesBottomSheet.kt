package ani.dantotsu.settings

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudstreamExtensionManager
import ani.dantotsu.cloudstream.CloudstreamRepositoryManager
import ani.dantotsu.cloudstream.ExtensionPlatform
import ani.dantotsu.databinding.BottomSheetCloudstreamRepositoryBinding
import ani.dantotsu.databinding.ItemRepoBinding
import ani.dantotsu.snackString
import com.xwray.groupie.GroupieAdapter
import com.xwray.groupie.viewbinding.BindableItem
import kotlinx.coroutines.launch

/** One repository URL in the Cloudstream repositories sheet. */
class CloudstreamRepoItem(
    val url: String,
    private val onRemove: (String) -> Unit,
) : BindableItem<ItemRepoBinding>() {

    override fun getLayout() = R.layout.item_repo

    override fun initializeViewBinding(view: View): ItemRepoBinding = ItemRepoBinding.bind(view)

    override fun bind(viewBinding: ItemRepoBinding, position: Int) {
        viewBinding.repoNameTextView.text = url
        viewBinding.repoDeleteImageView.setOnClickListener { onRemove(url) }
        viewBinding.repoCopyImageView.isVisible = false
    }
}

/**
 * Cloudstream repository management: add a repo.json link (or a shortcode), see the added
 * repositories and remove them. It is separate from the Aniyomi repositories sheet.
 */
class CloudstreamRepositoriesBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetCloudstreamRepositoryBinding? = null
    private val binding get() = _binding!!
    private val adapter = GroupieAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetCloudstreamRepositoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.repositoriesRecyclerView.layoutManager =
            LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
        binding.repositoriesRecyclerView.adapter = adapter

        binding.addButton.setOnClickListener { submit() }
        binding.cancelButton.setOnClickListener { dismiss() }
        binding.repositoryInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }

        loadRepositories()
    }

    private fun submit() {
        val input = binding.repositoryInput.text?.toString()?.trim().orEmpty()
        if (CloudstreamRepositoryManager.resolveUrl(input) == null) {
            binding.repositoryInputLayout.error = getString(R.string.cloudstream_repository_invalid)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val repo = CloudstreamRepositoryManager.addRepository(input)
            if (repo == null) {
                binding.repositoryInputLayout.error = getString(R.string.cloudstream_repository_failed)
                return@launch
            }
            binding.repositoryInputLayout.error = null
            binding.repositoryInput.setText("")
            snackString(getString(R.string.cloudstream_repository_added))
            loadRepositories()
            CloudstreamExtensionManager.requestRefresh()
        }
    }

    private fun loadRepositories() {
        val urls = CloudstreamRepositoryManager.repositories()
        adapter.clear()
        adapter.addAll(urls.map { CloudstreamRepoItem(it, ::remove) })
        binding.currentRepositoriesText.isVisible = urls.isNotEmpty()
        binding.repositoriesEmptyText.isVisible = urls.isEmpty()
    }

    private fun remove(url: String) {
        val context = context ?: return
        CloudstreamRepositoryManager.removeRepository(context, url)
        snackString(context.getString(R.string.cloudstream_repository_removed))
        loadRepositories()
        CloudstreamExtensionManager.requestRefresh()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
