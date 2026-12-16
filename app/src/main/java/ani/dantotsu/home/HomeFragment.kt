package ani.dantotsu.home

import android.animation.ObjectAnimator
import android.content.Intent
import android.graphics.drawable.Animatable
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LayoutAnimationController
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.Refresh
import ani.dantotsu.blurImage
import ani.dantotsu.bottomBar
import ani.dantotsu.connections.anilist.Anilist
import ani.dantotsu.connections.anilist.AnilistHomeViewModel
import ani.dantotsu.connections.anilist.getUserId
import ani.dantotsu.getThemeColor
import ani.dantotsu.currContext
import ani.dantotsu.databinding.FragmentHomeBinding
import ani.dantotsu.home.status.UserStatusAdapter
import ani.dantotsu.loadImage
import ani.dantotsu.media.Media
import ani.dantotsu.media.MediaAdaptor
import ani.dantotsu.media.MediaListViewActivity
import ani.dantotsu.media.user.ListActivity
import ani.dantotsu.profile.notification.NotificationActivity
import ani.dantotsu.navBarHeight
import ani.dantotsu.setSafeOnClickListener
import ani.dantotsu.setSlideIn
import ani.dantotsu.setSlideUp
import ani.dantotsu.settings.SettingsDialogFragment
import ani.dantotsu.widgets.GlassSettingsController
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefManager.asLiveBool
import ani.dantotsu.settings.saving.PrefName
import ani.dantotsu.snackString
import ani.dantotsu.statusBarHeight
import ani.dantotsu.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min


class HomeFragment : Fragment() {
    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    val model: AnilistHomeViewModel by activityViewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val scope = lifecycleScope
        Logger.log("HomeFragment")
        fun load() {
            Logger.log("Loading HomeFragment")
            if (activity != null && _binding != null) lifecycleScope.launch(Dispatchers.Main) {
                binding.homeUserName.text = Anilist.username
                binding.homeUserEpisodesWatched.text = Anilist.episodesWatched.toString()
                binding.homeUserChaptersRead.text = Anilist.chapterRead.toString()
                val bannerAnimations: Boolean = PrefManager.getVal(PrefName.BannerAnimations)
                blurImage(
                    if (bannerAnimations) binding.homeUserBg else binding.homeUserBgNoKen,
                    Anilist.bg
                )
                binding.homeUserDataProgressBar.visibility = View.GONE
                updateNotificationBadges()


                binding.homeAnimeList.setOnClickListener {
                    ContextCompat.startActivity(
                        requireActivity(), Intent(requireActivity(), ListActivity::class.java)
                            .putExtra("anime", true)
                            .putExtra("userId", Anilist.userid)
                            .putExtra("username", Anilist.username), null
                    )
                }
                binding.homeMangaList.setOnClickListener {
                    ContextCompat.startActivity(
                        requireActivity(), Intent(requireActivity(), ListActivity::class.java)
                            .putExtra("anime", false)
                            .putExtra("userId", Anilist.userid)
                            .putExtra("username", Anilist.username), null
                    )
                }

                binding.homeUserDataContainer.visibility = View.VISIBLE
                binding.homeUserDataContainer.layoutAnimation =
                    LayoutAnimationController(setSlideUp(), 0.25f)
                binding.homeAnimeList.visibility = View.VISIBLE
                binding.homeMangaList.visibility = View.VISIBLE
                binding.homeListContainer.layoutAnimation =
                    LayoutAnimationController(setSlideIn(), 0.25f)
            }
            else {
                snackString(currContext()?.getString(R.string.please_reload))
            }
        }
        binding.homeUserDataContainer.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val isLiquidGlassTheme = PrefManager.getVal<String>(PrefName.Theme) == "LIQUID_GLASS"
            if (isLiquidGlassTheme) {
                // Show Compose glass settings overlay
                GlassSettingsController.show()
            } else {
                val dialogFragment =
                    SettingsDialogFragment.newInstance(SettingsDialogFragment.Companion.PageType.HOME)
                dialogFragment.show(
                    (it.context as androidx.appcompat.app.AppCompatActivity).supportFragmentManager,
                    "dialog"
                )
            }
            true
        }
        binding.homeNotificationButton.setSafeOnClickListener {
            ContextCompat.startActivity(
                requireContext(),
                Intent(requireContext(), NotificationActivity::class.java),
                null
            )
        }
        binding.searchImageContainer.setSafeOnClickListener {
            SearchBottomSheet.newInstance().show(
                (it.context as androidx.appcompat.app.AppCompatActivity).supportFragmentManager,
                "search"
            )
        }
        binding.homeContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = navBarHeight + (88 * resources.displayMetrics.density).toInt()
        }
        binding.homeUserBg.updateLayoutParams { height += statusBarHeight }
        binding.homeUserBgNoKen.updateLayoutParams { height += statusBarHeight }
        binding.homeTopContainer.updatePadding(top = statusBarHeight)

        var reached = false
        val duration = ((PrefManager.getVal(PrefName.AnimationSpeed) as Float) * 200).toLong()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            binding.homeScroll.setOnScrollChangeListener { _, _, _, _, _ ->
                if (!binding.homeScroll.canScrollVertically(1)) {
                    reached = true
                    bottomBar?.animate()?.translationZ(0f)?.setDuration(duration)?.start()
                    bottomBar?.let { bar ->
                        ObjectAnimator.ofFloat(bar, "elevation", 4f, 0f).setDuration(duration).start()
                    }
                } else {
                    if (reached) {
                        bottomBar?.animate()?.translationZ(12f)?.setDuration(duration)?.start()
                        bottomBar?.let { bar ->
                            ObjectAnimator.ofFloat(bar, "elevation", 0f, 4f).setDuration(duration).start()
                        }
                    }
                }
            }
        }
        var height = statusBarHeight
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val displayCutout = activity?.window?.decorView?.rootWindowInsets?.displayCutout
            if (displayCutout != null) {
                if (displayCutout.boundingRects.size > 0) {
                    height =
                        max(
                            statusBarHeight,
                            min(
                                displayCutout.boundingRects[0].width(),
                                displayCutout.boundingRects[0].height()
                            )
                        )
                }
            }
        }
        binding.homeRefresh.setSlingshotDistance(height + 128)
        binding.homeRefresh.setProgressViewEndTarget(false, height + 128)
        binding.homeRefresh.setOnRefreshListener {
            Refresh.activity[1]!!.postValue(true)
        }

        //UserData
        binding.homeUserDataProgressBar.visibility = View.VISIBLE
        binding.homeUserDataContainer.visibility = View.GONE
        fragment.initRecyclerView
        model.loaded = true
        model.setListImages()
        model.setUserStatus()
        model.loadContinueAnime()
        model.loadContinueReading()
        model.loadFavAnime()
        model.loadPlannedAnime()
        model.loadFavManga()
        model.loadPlannedManga()
        model.loadUserStatus()
        model.loadRecommendation()
        model.loadHelden()
        model.empty.postValue(false)
        containers.forEach {
            it.visibility = View.VISIBLE
        }
        binding.homeDantotsuContainer.visibility = View.VISIBLE // false
        binding.homeDantotsuIcon.setSafeOnClickListener {
            (binding.homeDantotsuIcon.drawable as? Animatable)?.start()
        }
        binding.homeDantotsuContainer.startAnimation(setSlideUp())
        binding.homeCacheLayoutContainer.visibility = View.VISIBLE
        binding.homeCacheLayoutProgressBar.visibility = View.VISIBLE
        binding.homeCacheEmpty.visibility = View.GONE
        binding.homeCacheRecyclerView.visibility = View.GONE
        binding.homeCacheRecyclerView.adapter =
            MediaAdaptor(0, arrayOf().toLinedList(), requireActivity(), showCountdown = true)
        binding.homeCacheRecyclerView.layoutManager = LinearLayoutManager(
            requireContext(),
            LinearLayoutManager.HORIZONTAL,
            false
        )
        binding.homeCacheMore.setOnClickListener {
            ContextCompat.startActivity(
                requireContext(),
                Intent(requireContext(), MediaListViewActivity::class.java)
                    .putExtra("title", getString(R.string.cache)),
                null
            )
        }
        binding.homeCachetitle.visibility = View.VISIBLE
        binding.homeCacheListForEachIndexed { i, container ->
            if (i == 0) {
                container.visibility = View.VISIIBLE
                container.startAnimation(setSlideIn())
            } else {
                container.visibility = View.GONE
            }
        }

        binding.homeDantotsuContainer.startAnimation(setSlideUp())
        binding.homeDantotsuIcon.setOnClickListener {
            (currContext() as? androidx.appcompat.app.AppCompatActivity).finish()
        }
    }

    private fun updateNotificationBadges() {
        val unread = Anilist.unreadNotificationCount
        val show = unread > 0 && PrefManager.getVal<Boolean>(PrefName.ShowNotificationRedDot)
        _binding?.let { b ->
            b.homeNotificationCount.visibility = if (show) View.VISIBLEE else View.GONE
            b.homeNotificationCount.text = unread.toString()
            b.homeNotificationBadge.visibility = if (show) View.VISIBLE else View.GONE
            b.homeNotificationBadge.text = unread.toString()
        }
    }

    override fun onResume() {
        if (!model.loaded) Refresh.activity[1]!!.postValue(true)
        if (_binding != null) {
            updateNotificationBadges()
        }
        super.onResume()
    }
}