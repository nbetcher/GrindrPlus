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

        findClass(shuffleUiState).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_SHUFFLE_ENABLED), false) // shuffleEnabled
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLED), false) // isShuffled
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLING), false) // isShuffling
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_SHOW_SHUFFLE_TOOLTIP), false) // showShuffleTooltip
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_IS_SHUFFLE_TOP_BAR_VISIBLE), false) // isShuffleTopBarVisible
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_SHOW_SHUFFLE_UPSELL), false) // showShuffleUpsell
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_IS_DISABLED_BY_FAVORITES), true)  // isDisabledByFavorites
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_IS_DISABLED_BY_RIGHT_NOW), true)  // isDisabledByRightNow
            setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_SHUFFLE_UI_STATE_RESHOW_TOP_BAR_AFTER_TURNING_OFF_BLOCKING_FILTERS), false) // reshowTopBarAfterTurningOffBlockingFilters
        }

        if (GrindrNames.has(K.BROWSE_VIEW_STATE)) {
            findClass(viewState).hookConstructor(HookStage.AFTER) { param ->
                setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_VIEW_STATE_IS_RIGHT_NOW_UPSELL_BANNER_VISIBLE), false) // isRightNowUpsellBannerVisible
                setObjectField(param.thisObject(), GrindrNames.name(K.BROWSE_VIEW_STATE_SHOULD_SHOW_FLOATING_RATING_BANNER), false) // shouldShowFloatingRatingBanner
            }
        }
    }
}