package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.setObjectField

class DisableShuffle : Hook(
    "Disable shuffle",
    "Forcefully disable the shuffle feature"
) {
    private val viewState get() = GrindrNames.name(K.BROWSE_VIEW_STATE) // search for 'ViewState(isRefreshing='
    private val shuffleUiState get() = GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE) // search for 'ShuffleUiState(isShuffleEnabled='

    override fun init() {
        // Newer Grindr removed shuffle (and the two grid banners below), so there is nothing to switch off.
        if (!GrindrNames.has(K.BROWSE_SHUFFLE_UI_STATE)) {
            logi("This Grindr version has no shuffle; nothing to switch off")
            return
        }

        val wanted = listOf(
            K.BROWSE_SHUFFLE_UI_STATE_SHUFFLE_ENABLED to false,
            K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLED to false,
            K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLING to false,
            K.BROWSE_SHUFFLE_UI_STATE_SHOW_SHUFFLE_TOOLTIP to false,
            K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLE_TOP_BAR_VISIBLE to false,
            K.BROWSE_SHUFFLE_UI_STATE_SHOW_SHUFFLE_UPSELL to false,
            K.BROWSE_SHUFFLE_UI_STATE_IS_DISABLED_BY_FAVORITES to true,
            K.BROWSE_SHUFFLE_UI_STATE_IS_DISABLED_BY_RIGHT_NOW to true,
            K.BROWSE_SHUFFLE_UI_STATE_RESHOW_TOP_BAR_AFTER_TURNING_OFF_BLOCKING_FILTERS to false,
        )
        // One missing name must not keep the others from being set.
        val (known, missing) = wanted.partition { (key, _) -> GrindrNames.has(key) }
        if (missing.isNotEmpty()) {
            logi("Not in this Grindr version, left out: ${missing.joinToString { it.first }}")
        }
        val fields = known.map { (key, value) -> GrindrNames.name(key) to value }

        findClass(shuffleUiState).hookConstructor(HookStage.AFTER) { param ->
            fields.forEach { (field, value) -> setObjectField(param.thisObject(), field, value) }
        }

        if (GrindrNames.has(K.BROWSE_VIEW_STATE)) {
            findClass(viewState).hookConstructor(HookStage.AFTER) { param ->
                setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_VIEW_STATE_IS_RIGHT_NOW_UPSELL_BANNER_VISIBLE), false) // isRightNowUpsellBannerVisible
                setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_VIEW_STATE_SHOULD_SHOW_FLOATING_RATING_BANNER), false) // shouldShowFloatingRatingBanner
            }
        }
    }
}