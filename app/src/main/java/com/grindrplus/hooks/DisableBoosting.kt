package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.newInstance
import de.robv.android.xposed.XposedHelpers.setObjectField

class DisableBoosting : Hook(
    "Disable boosting",
    "Get rid of all upsells related to boosting"
) {
    private val drawerProfileUiState get() = GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE) // search for 'DrawerProfileUiState(showBoostMeButton='
    private val radarUiModel get() = GrindrNames.name(K.BOOST_RADAR_UI_MODEL) // search for 'RadarUiModel(boostButton='
    private val fabUiModel get() = GrindrNames.name(K.BOOST_FAB_UI_MODEL)
    private val rightNowMicrosFabUiModel get() =
        GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL)

    private val boostStateClass get() =
        GrindrNames.name(K.BOOST_MICROS_DRAWER_ITEM_STATE_UNAVAILABLE)

	private val navbarClass get() = GrindrNames.name(K.HOME_BOTTOM_NAVIGATION_UI_MODEL)
	private val smallPersistentVector = "kotlinx.collections.immutable.implementations.immutableList.SmallPersistentVector"

    override fun init() {
        findClass(drawerProfileUiState).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_BOOST_ME_BUTTON), false) // showBoostMeButton
            setObjectField(
                param.thisObject(),
                GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_BOOST_BUTTON_STATE),
                newInstance(findClass(boostStateClass))
            ) // boostButtonState
            setObjectField(
                param.thisObject(),
                GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_ROAM_BUTTON_STATE),
                newInstance(findClass(boostStateClass))
            ) // roamButtonState
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_RN_BOOST_CARD), false) // showRNBoostCard
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_DAY_PASS_ITEM), null) // showDayPassItem
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_UNLIMITED_WEEKLY_SUBSCRIPTION_ITEM), null) // unlimitedWeeklySubscriptionItem
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_IS_RIGHT_NOW_AVAILABLE), false) // isRightNowAvailable
			setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_MEGA_BOOST), false) // showMegaBoost
        }

        findClass(radarUiModel).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RADAR_UI_MODEL_BOOST_BUTTON), null) // boostButton
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RADAR_UI_MODEL_ROAM_BUTTON), null) // roamButton
        }

        findClass(fabUiModel).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_FAB_UI_MODEL_IS_VISIBLE), false) // isVisible
        }

        findClass(rightNowMicrosFabUiModel).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_BOOST_FAB_VISIBLE), false) // isBoostFabVisible
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_CLICK_ENABLED), false) // isClickEnabled
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_FAB_VISIBLE), false) // isFabVisible
        }

        val spvConstructor = findClass(smallPersistentVector).constructors[0]

		findClass(navbarClass).hookConstructor(HookStage.BEFORE) { param ->
			val routesIndex = GrindrNames.arg(K.CTOR_HOME_SCREEN_BOTTOM_NAVIGATION_UI_MODEL_ROUTES)
			val routeList = param.args()[routesIndex] as List<*>
			val storeRoute = GrindrNames.name(K.HOME_BOTTOM_NAVIGATION_ROUTE_STORE)
			val newRouteArray =	routeList.filter { it?.javaClass?.simpleName != storeRoute }.toTypedArray()
			val newRouteList = spvConstructor.newInstance(newRouteArray)

			param.setArg(routesIndex, newRouteList)
		}

        // the two anonymous functions that get called to invoke the annoying tooltip
        // respectively: showRadarTooltip.<anonymous> and showTapsAndViewedMePopup
        // search for:
        //   ???     - 'com.grindrapp.android.ui.home.HomeActivity$showTapsAndViewedMePopup$1$1'
        //   ???     - 'com.grindrapp.android.ui.home.HomeActivity.showTapsAndViewedMePopup.<anonymous> (HomeActivity.kt'
        //   ???     - 'com.grindrapp.android.ui.home.HomeActivity.showTapsAndViewedMePopup.<anonymous>.<anonymous> (HomeActivity.kt'
		//   "Il.w0" - 'com.grindrapp.android.ui.home.HomeActivity$subscribeForBoostRedeem$1'
		// TODO find the showTapsAndViewedMePopup in 25.20.0
        listOf(GrindrNames.name(K.HOME_TOOLTIP_LAMBDA)).forEach {
            findClass(it).hook("invoke", HookStage.BEFORE) { param ->
                param.setResult(null)
            }
        }
    }
}