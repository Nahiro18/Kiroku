package ani.dantotsu.settings

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.R
import ani.dantotsu.cloudstream.ExtensionPlatform
import ani.dantotsu.databinding.BottomSheetPlatformPickerBinding

/**
 * Bottom sheet that switches the extensions screen between the Aniyomi and the Cloudstream
 * platform. The current platform is marked with a check mark.
 */
class ExtensionPlatformPickerSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetPlatformPickerBinding? = null
    private val binding get() = _binding!!

    private var current: ExtensionPlatform = ExtensionPlatform.ANIYOMI
    private var onPick: ((ExtensionPlatform) -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetPlatformPickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        bindRow(ExtensionPlatform.ANIYOMI, binding.aniyomiRow, binding.aniyomiCheck)
        bindRow(ExtensionPlatform.CLOUDSTREAM, binding.cloudstreamRow, binding.cloudstreamCheck)

        binding.aniyomiRow.setOnClickListener { pick(ExtensionPlatform.ANIYOMI) }
        binding.cloudstreamRow.setOnClickListener { pick(ExtensionPlatform.CLOUDSTREAM) }
    }

    private fun bindRow(platform: ExtensionPlatform, row: View, check: ImageView) {
        val selected = platform == current
        row.setBackgroundResource(
            if (selected) R.drawable.bg_platform_option_selected else R.drawable.bg_platform_option,
        )
        check.isVisible = selected
    }

    private fun pick(platform: ExtensionPlatform) {
        onPick?.invoke(platform)
        dismiss()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun newInstance(
            current: ExtensionPlatform,
            onPick: (ExtensionPlatform) -> Unit,
        ): ExtensionPlatformPickerSheet = ExtensionPlatformPickerSheet().apply {
            this.current = current
            this.onPick = onPick
        }
    }
}

/** Entry point used by the toolbar logo. */
object ExtensionPlatformPicker {

    fun show(context: Context, current: ExtensionPlatform, onPick: (ExtensionPlatform) -> Unit) {
        val activity = context as? FragmentActivity ?: return
        ExtensionPlatformPickerSheet.newInstance(current, onPick)
            .show(activity.supportFragmentManager, "platform_picker")
    }
}
