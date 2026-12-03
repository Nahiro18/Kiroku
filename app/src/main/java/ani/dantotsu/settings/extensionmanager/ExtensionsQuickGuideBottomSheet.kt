package ani.dantotsu.settings.extensionmanager

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import ani.dantotsu.BottomSheetDialogFragment
import ani.dantotsu.R
import ani.dantotsu.databinding.BottomSheetExtensionsQuickGuideBinding
import ani.dantotsu.runtime.ExtensionRuntime
import com.google.android.material.color.MaterialColors

/**
 * "Extensions Quick Guide" shown from the info button on the Sources screen.
 *
 * It reports whether the extension runtime is active and lists the three things the
 * screen is built around: repositories, pinning and filtering.
 */
class ExtensionsQuickGuideBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetExtensionsQuickGuideBinding? = null
    private val binding get() = _binding!!
    private var onManageEngines: (() -> Unit)? = null
    private var onStartInteractiveGuide: (() -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = BottomSheetExtensionsQuickGuideBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.closeGuideButton.setOnClickListener { dismiss() }
        binding.gotItButton.setOnClickListener { dismiss() }
        binding.manageRuntime.setOnClickListener {
            dismiss()
            onManageEngines?.invoke()
        }
        binding.interactiveGuideButton.setOnClickListener {
            dismiss()
            onStartInteractiveGuide?.invoke()
        }
        bindRuntimeStatus()
        bindCredit()
    }

    /**
     * Credits the runtime Kiroku only loads: extension code runs in RyanYuuki's upstream
     * AnymeXExtensionRuntimeBridge, and the Kotlin SDK on top of it is universal-anymex-kotlin.
     */
    private fun bindCredit() {
        val bridge = getString(R.string.ext_mgr_guide_credit_bridge)
        val sdk = getString(R.string.ext_mgr_guide_credit_sdk)
        val credit = SpannableStringBuilder(
            getString(R.string.ext_mgr_guide_credit, bridge, sdk),
        )
        credit.linkify(bridge, ExtensionRuntime.UPSTREAM_REPOSITORY)
        credit.linkify(sdk, ExtensionRuntime.KOTLIN_SDK_REPOSITORY)
        binding.runtimeCredit.text = credit
        binding.runtimeCredit.movementMethod = LinkMovementMethod.getInstance()
    }

    private fun SpannableStringBuilder.linkify(label: String, url: String) {
        val start = indexOf(label)
        if (start < 0) return
        setSpan(URLSpan(url), start, start + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun bindRuntimeStatus() {
        val context = requireContext()
        // One working engine is enough: the status used to follow only the Tachiyomi switch, so a
        // phone with CloudStream (or Kotatsu) switched on still read "Extension Runtime Inactive"
        // while those sources worked fine.
        val enabledEngines = ExtensionEngine.entries.filter { it.isEnabled }
        val active = enabledEngines.isNotEmpty() || ExtensionRuntime.isEnabled
        val activeColor = ContextCompat.getColor(context, R.color.ext_mgr_active_green)
        val mutedColor = MaterialColors.getColor(
            binding.runtimeStatusTitle,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
        )
        if (active) {
            binding.runtimeStatusTitle.setText(R.string.ext_mgr_guide_status_active)
            binding.runtimeStatusTitle.setTextColor(activeColor)
            binding.runtimeStatusIcon.imageTintList = ColorStateList.valueOf(activeColor)
            binding.runtimeStatusIcon.setImageResource(R.drawable.ic_circle_check)
            binding.runtimeStatusDescription.text = if (enabledEngines.isEmpty()) {
                getString(R.string.ext_mgr_guide_status_active_desc)
            } else {
                getString(
                    R.string.ext_mgr_guide_status_active_engines,
                    enabledEngines.joinToString(", ") { it.label },
                )
            }
        } else {
            binding.runtimeStatusTitle.setText(R.string.ext_mgr_guide_status_inactive)
            binding.runtimeStatusTitle.setTextColor(mutedColor)
            binding.runtimeStatusIcon.imageTintList = ColorStateList.valueOf(mutedColor)
            binding.runtimeStatusIcon.setImageResource(R.drawable.ic_round_info_24)
            binding.runtimeStatusDescription.setText(R.string.ext_mgr_guide_status_inactive_desc)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        fun newInstance(
            onManageEngines: () -> Unit,
            onStartInteractiveGuide: () -> Unit,
        ): ExtensionsQuickGuideBottomSheet =
            ExtensionsQuickGuideBottomSheet().apply {
                this.onManageEngines = onManageEngines
                this.onStartInteractiveGuide = onStartInteractiveGuide
            }
    }
}
