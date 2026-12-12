package ani.dantotsu.media

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.databinding.BottomSheetSourcePickerBinding
import ani.dantotsu.databinding.ItemSourcePickerBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors

/**
 * The source picker of the watch screen: a bottom sheet with one card per source, its icon and
 * a check mark on the source in use. It replaces the tiny drop-down that the source field used
 * to open, so long names and source icons fit.
 */
object SourcePickerSheet {

    /** One row: the source name and the icon of its extension, when it has one. */
    data class Entry(val label: String, val icon: Drawable?)

    fun show(
        context: Context,
        title: CharSequence,
        entries: List<Entry>,
        selected: Int,
        onPick: (Int) -> Unit,
    ) {
        if (entries.isEmpty()) return
        val dialog = BottomSheetDialog(context)
        val binding = BottomSheetSourcePickerBinding.inflate(LayoutInflater.from(context))
        binding.sourcePickerTitle.text = title
        binding.sourcePickerList.layoutManager = LinearLayoutManager(context)
        binding.sourcePickerList.adapter = Adapter(
            entries = entries,
            selected = selected.takeIf { it in entries.indices } ?: 0,
        ) { index ->
            dialog.dismiss()
            onPick(index)
        }
        dialog.setContentView(binding.root)
        dialog.behavior.apply {
            skipCollapsed = false
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.show()
    }

    private class Adapter(
        private val entries: List<Entry>,
        private val selected: Int,
        private val onPick: (Int) -> Unit,
    ) : RecyclerView.Adapter<Adapter.Holder>() {

        override fun getItemCount() = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemSourcePickerBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = holder.binding
            val entry = entries[position]
            val isSelected = position == selected
            row.sourcePickerLabel.text = entry.label
            row.sourcePickerCheck.isVisible = isSelected
            if (entry.icon != null) {
                row.sourcePickerIcon.setPadding(0, 0, 0, 0)
                row.sourcePickerIcon.imageTintList = null
                row.sourcePickerIcon.setImageDrawable(entry.icon)
            } else {
                val pad = (8 * row.root.resources.displayMetrics.density).toInt()
                row.sourcePickerIcon.setPadding(pad, pad, pad, pad)
                row.sourcePickerIcon.imageTintList = null
                row.sourcePickerIcon.setImageResource(ani.dantotsu.R.drawable.ic_round_source_24)
            }
            row.root.setCardBackgroundColor(
                MaterialColors.getColor(
                    row.root,
                    if (isSelected) com.google.android.material.R.attr.colorSecondaryContainer
                    else com.google.android.material.R.attr.colorSurfaceVariant,
                )
            )
            row.root.setOnClickListener { onPick(holder.bindingAdapterPosition) }
        }

        class Holder(val binding: ItemSourcePickerBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
