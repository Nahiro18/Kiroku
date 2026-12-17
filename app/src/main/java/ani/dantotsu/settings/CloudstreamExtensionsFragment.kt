package ani.dantotsu.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.cloudstream.CloudstreamExtensionManager
import ani.dantotsu.cloudstream.CloudstreamInstalledPlugin
import ani.dantotsu.cloudstream.CloudstreamPluginEntry
import ani.dantotsu.databinding.FragmentCloudstreamExtensionsBinding
import ani.dantotsu.databinding.ItemCloudstreamExtensionBinding
import ani.dantotsu.snackString
import com.bumptech.glide.Glide
import kotlinx.coroutines.launch
import java.util.Locale

private fun RecyclerView.useSimpleLayout() {
    layoutManager = LinearLayoutManager(context)
}

private fun android.widget.ImageView.loadPluginIcon(url: String?) {
    if (url.isNullOrBlank()) {
        setImageResource(R.drawable.ic_extension)
    } else {
        Glide.with(context).load(url).placeholder(R.drawable.ic_extension)
            .into(this)
    }
}

/** Available Cloudstream plugins of the added repositories. */
class CloudstreamExtensionsFragment : Fragment(), SearchQueryHandler {

    private var _binding: FragmentCloudstreamExtensionsBinding? = null
    private val binding get() = _binding!!

    private var entries: List<CloudstreamPluginEntry> = emptyList()
    private var query = ""
    private val adapter = AvailableAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentCloudstreamExtensionsBinding.inflate(inflater, container, false)
        binding.allExtensionsRecyclerView.useSimpleLayout()
        binding.allExtensionsRecyclerView.adapter = adapter
        adapter.onInstall = ::install
        load()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                CloudstreamExtensionManager.refreshTicks.collect { load() }
            }
        }
        return binding.root
    }

    private fun load() {
        viewLifecycleOwner.lifecycleScope.launch {
            entries = runCatching { CloudstreamExtensionManager.available() }
                .getOrElse {
                    snackString(requireContext().getString(R.string.cloudstream_repository_failed))
                    emptyList()
                }
            applyFilter()
        }
    }

    private fun applyFilter() {
        val text = query.lowercase(Locale.ROOT)
        val filtered = if (text.isEmpty()) entries else entries.filter {
            it.plugin.name.lowercase(Locale.ROOT).contains(text) ||
                it.repositoryName.lowercase(Locale.ROOT).contains(text)
        }
        adapter.submitList(filtered)
        val empty = filtered.isEmpty()
        binding.extensionsEmptyText.isVisible = empty
        binding.extensionsEmptyText.setText(R.string.cloudstream_no_available)
    }

    private fun install(entry: CloudstreamPluginEntry) {
        val context = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { CloudstreamExtensionManager.install(entry) }
                .onSuccess {
                    snackString(context.getString(R.string.cloudstream_installed_success, it.name))
                    adapter.notifyDataSetChanged()
                    CloudstreamExtensionManager.requestRefresh()
                }
                .onFailure {
                    snackString(
                        context.getString(R.string.cloudstream_install_failed, entry.plugin.name),
                    )
                }
        }
    }

    override fun updateContentBasedOnQuery(query: String?) {
        this.query = query?.trim().orEmpty()
        applyFilter()
    }

    override fun notifyDataChanged() {
        load()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class AvailableAdapter :
        ListAdapter<CloudstreamPluginEntry, AvailableAdapter.Holder>(DIFF) {

        var onInstall: ((CloudstreamPluginEntry) -> Unit)? = null

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                ItemCloudstreamExtensionBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false,
                ),
            )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = getItem(position)
            val plugin = entry.plugin
            holder.b.extensionNameTextView.text = plugin.name
            val version = plugin.language?.takeIf { it.isNotBlank() }?.let {
                "v${plugin.version} · $it"
            } ?: "v${plugin.version}"
            holder.b.extensionVersionTextView.text = version
            holder.b.extensionIconImageView.loadPluginIcon(plugin.iconUrl)
            holder.b.deleteTextView.isVisible = false
            holder.b.settingsImageView.isVisible = false
            holder.b.updateTextView.isVisible = true
            holder.b.updateTextView.setImageResource(R.drawable.ic_download_24)
            holder.b.updateTextView.setOnClickListener { onInstall?.invoke(entry) }
        }

        inner class Holder(val b: ItemCloudstreamExtensionBinding) :
            RecyclerView.ViewHolder(b.root)
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<CloudstreamPluginEntry>() {
            override fun areItemsTheSame(a: CloudstreamPluginEntry, b: CloudstreamPluginEntry) =
                a.key == b.key

            override fun areContentsTheSame(a: CloudstreamPluginEntry, b: CloudstreamPluginEntry) =
                a == b
        }
    }
}

/** The Cloudstream plugins installed on this device. */
class CloudstreamInstalledFragment : Fragment(), SearchQueryHandler {

    private var _binding: FragmentCloudstreamExtensionsBinding? = null
    private val binding get() = _binding!!

    private var installed: List<CloudstreamInstalledPlugin> = emptyList()
    private var query = ""
    private val adapter = InstalledAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentCloudstreamExtensionsBinding.inflate(inflater, container, false)
        binding.allExtensionsRecyclerView.useSimpleLayout()
        binding.allExtensionsRecyclerView.adapter = adapter
        adapter.onRemove = ::remove
        adapter.onUpdate = ::update
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                CloudstreamExtensionManager.installed.collect { list ->
                    installed = list
                    applyFilter()
                }
            }
        }
        return binding.root
    }

    private fun applyFilter() {
        val text = query.lowercase(Locale.ROOT)
        val filtered = if (text.isEmpty()) installed else installed.filter {
            it.name.lowercase(Locale.ROOT).contains(text)
        }
        adapter.submitList(filtered)
        val empty = filtered.isEmpty()
        binding.extensionsEmptyText.isVisible = empty
        binding.extensionsEmptyText.setText(R.string.cloudstream_no_installed)
    }

    private fun remove(plugin: CloudstreamInstalledPlugin) {
        AlertDialog.Builder(requireContext())
            .setMessage(requireContext().getString(R.string.cloudstream_uninstall_confirm, plugin.name))
            .setPositiveButton(R.string.cloudstream_uninstall) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    runCatching { CloudstreamExtensionManager.uninstall(plugin) }
                        .onSuccess {
                            snackString(
                                requireContext().getString(
                                    R.string.cloudstream_uninstalled_success, plugin.name,
                                ),
                            )
                        }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun update(plugin: CloudstreamInstalledPlugin) {
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { CloudstreamExtensionManager.update(plugin) }
                .onSuccess {
                    snackString(requireContext().getString(R.string.cloudstream_installed_success, it.name))
                }
                .onFailure {
                    snackString(
                        requireContext().getString(R.string.cloudstream_install_failed, plugin.name),
                    )
                }
        }
    }

    override fun updateContentBasedOnQuery(query: String?) {
        this.query = query?.trim().orEmpty()
        applyFilter()
    }

    override fun notifyDataChanged() {
        applyFilter()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class InstalledAdapter :
        ListAdapter<CloudstreamInstalledPlugin, InstalledAdapter.Holder>(DIFF) {

        var onRemove: ((CloudstreamInstalledPlugin) -> Unit)? = null
        var onUpdate: ((CloudstreamInstalledPlugin) -> Unit)? = null

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                ItemCloudstreamExtensionBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false,
                ),
            )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val plugin = getItem(position)
            holder.b.extensionNameTextView.text = plugin.name
            val version = plugin.language?.takeIf { it.isNotBlank() }?.let {
                "v${plugin.version} · $it"
            } ?: "v${plugin.version}"
            holder.b.extensionVersionTextView.text = version
            holder.b.extensionIconImageView.loadPluginIcon(plugin.iconUrl)
            holder.b.settingsImageView.isVisible = false
            holder.b.updateTextView.isVisible = !plugin.pluginUrl.isNullOrBlank()
            holder.b.updateTextView.setOnClickListener { onUpdate?.invoke(plugin) }
            holder.b.deleteTextView.isVisible = true
            holder.b.deleteTextView.setOnClickListener { onRemove?.invoke(plugin) }
        }

        inner class Holder(val b: ItemCloudstreamExtensionBinding) :
            RecyclerView.ViewHolder(b.root)
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<CloudstreamInstalledPlugin>() {
            override fun areItemsTheSame(
                a: CloudstreamInstalledPlugin,
                b: CloudstreamInstalledPlugin,
            ) = a.filePath == b.filePath

            override fun areContentsTheSame(
                a: CloudstreamInstalledPlugin,
                b: CloudstreamInstalledPlugin,
            ) = a == b
        }
    }
}
