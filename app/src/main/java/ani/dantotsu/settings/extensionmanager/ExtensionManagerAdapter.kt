package ani.dantotsu.settings.extensionmanager

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.databinding.ItemExtensionManagedBinding
import ani.dantotsu.databinding.ItemExtensionSectionBinding
import com.bumptech.glide.Glide
import com.google.android.material.color.MaterialColors

/**
 * Adapter behind the Sources list. It renders language section headers (collapsible) and the
 * extensions inside them.
 */
class ExtensionManagerAdapter(
    private val onSectionClick: (ExtensionRow.Section) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<ExtensionRow> = emptyList()

    fun submit(newRows: List<ExtensionRow>) {
        rows = newRows
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is ExtensionRow.Section -> TYPE_SECTION
        is ExtensionRow.Entry -> TYPE_ENTRY
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SECTION -> SectionHolder(ItemExtensionSectionBinding.inflate(inflater, parent, false))
            else -> EntryHolder(ItemExtensionManagedBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is ExtensionRow.Section -> (holder as SectionHolder).bind(row)
            is ExtensionRow.Entry -> (holder as EntryHolder).bind(row.item)
        }
    }

    private inner class SectionHolder(
        private val binding: ItemExtensionSectionBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(section: ExtensionRow.Section) {
            val context = binding.root.context
            binding.sectionTitle.text = section.title
            binding.sectionCount.text = context.getString(R.string.ext_mgr_extensions_count, section.count)
            binding.sectionChevron.rotation = if (section.collapsed) -90f else 0f
            binding.sectionLayout.setOnClickListener { onSectionClick(section) }
        }
    }

    private inner class EntryHolder(
        private val binding: ItemExtensionManagedBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ExtensionItem) {
            val context = binding.root.context
            binding.extensionName.text = item.name
            binding.extensionVersion.text = buildString {
                append(item.version)
                if (item.updateAvailable) {
                    if (isNotEmpty()) append(" • ")
                    append(context.getString(R.string.ext_mgr_update_available))
                }
            }

            if (item.icon != null) {
                binding.extensionIcon.setImageDrawable(item.icon)
                binding.extensionIcon.imageTintList = null
            } else if (!item.iconUrl.isNullOrBlank()) {
                binding.extensionIcon.imageTintList = null
                Glide.with(binding.extensionIcon)
                    .load(item.iconUrl)
                    .placeholder(R.drawable.ic_extension)
                    .error(R.drawable.ic_extension)
                    .into(binding.extensionIcon)
            } else {
                binding.extensionIcon.setImageResource(R.drawable.ic_extension)
                binding.extensionIcon.imageTintList = ColorStateList.valueOf(
                    MaterialColors.getColor(binding.extensionIcon, com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
            }

            val pin = item.onTogglePin
            binding.extensionPin.isVisible = pin != null
            if (pin != null) {
                binding.extensionPin.imageTintList = ColorStateList.valueOf(
                    MaterialColors.getColor(
                        binding.extensionPin,
                        if (item.pinned) com.google.android.material.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                )
                binding.extensionPin.setOnClickListener { pin() }
            }

            val action = if (item.installed) item.onRemove else item.onInstall
            binding.extensionAction.isVisible = action != null
            binding.extensionAction.setImageResource(
                if (item.installed) R.drawable.ic_round_delete_24 else R.drawable.ic_download_24
            )
            binding.extensionAction.contentDescription = context.getString(
                if (item.installed) R.string.ext_mgr_delete else R.string.ext_mgr_install
            )
            action?.let { run -> binding.extensionAction.setOnClickListener { run() } }

            val configure = item.onConfigure
            binding.root.isClickable = configure != null
            binding.root.setOnClickListener(configure?.let { open -> View.OnClickListener { open() } })
        }
    }

    private companion object {
        const val TYPE_SECTION = 0
        const val TYPE_ENTRY = 1
    }
}
