package ani.dantotsu.settings.extensionmanager

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.databinding.BottomSheetManageEnginesBinding
import ani.dantotsu.databinding.ItemEngineToggleBinding
import ani.dantotsu.runtime.ExtensionRuntime

/**
 * "Manage Extension Engines" sheet: every external runtime engine with an enable switch.
 * Toggling an engine persists the preference and asks the activity to rebuild its lists.
 */
class ManageEnginesBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetManageEnginesBinding? = null
    private val binding get() = _binding!!
    private var onChanged: (() -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetManageEnginesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.closeEnginesButton.setOnClickListener { dismiss() }
        binding.enginesRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.enginesRecyclerView.adapter = EnginesAdapter()
    }

    private inner class EnginesAdapter : RecyclerView.Adapter<EngineHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EngineHolder =
            EngineHolder(
                ItemEngineToggleBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )

        override fun getItemCount(): Int = ExtensionEngine.entries.size

        override fun onBindViewHolder(holder: EngineHolder, position: Int) {
            holder.bind(ExtensionEngine.entries[position])
        }
    }

    private inner class EngineHolder(
        private val binding: ItemEngineToggleBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(engine: ExtensionEngine) {
            binding.engineIcon.setImageResource(engine.icon)
            binding.engineName.text = engine.sheetLabel
            binding.engineDescription.text = engine.description
            binding.engineSwitch.isChecked = engine.isEnabled
            binding.engineSwitch.setOnCheckedChangeListener { _, checked ->
                engine.setEnabled(checked)
                // The runtime lives or dies with the Tachiyomi / Aniyomi engine: on means
                // extensions run inside Kiroku, off means they are installed by the phone.
                if (engine == ExtensionEngine.TACHIYOMI) ExtensionRuntime.setEnabled(checked)
                onChanged?.invoke()
            }
            binding.root.setOnClickListener {
                binding.engineSwitch.isChecked = !binding.engineSwitch.isChecked
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun newInstance(onChanged: () -> Unit): ManageEnginesBottomSheet =
            ManageEnginesBottomSheet().apply { this.onChanged = onChanged }
    }
}
