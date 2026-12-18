package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.newInstance
import de.robv.android.xposed.XposedHelpers.setObjectField
import java.lang.reflect.Field
import java.lang.reflect.Modifier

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
        if (hasAll(
                K.BOOST_DRAWER_PROFILE_UI_STATE,
                K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_BOOST_ME_BUTTON,
                K.BOOST_DRAWER_PROFILE_UI_STATE_BOOST_BUTTON_STATE,
                K.BOOST_DRAWER_PROFILE_UI_STATE_ROAM_BUTTON_STATE,
                K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_RN_BOOST_CARD,
                K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_DAY_PASS_ITEM,
                K.BOOST_DRAWER_PROFILE_UI_STATE_UNLIMITED_WEEKLY_SUBSCRIPTION_ITEM,
                K.BOOST_DRAWER_PROFILE_UI_STATE_IS_RIGHT_NOW_AVAILABLE,
                K.BOOST_DRAWER_PROFILE_UI_STATE_SHOW_MEGA_BOOST,
                K.BOOST_MICROS_DRAWER_ITEM_STATE_UNAVAILABLE
            )
        ) {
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
        } else logi("Side menu not in this Grindr version, skipping that part")

        // Newer Grindr has no radar boost button, and its radar roam button must never be null,
        // so this part runs only where the old radar model is found.
        if (hasAll(K.BOOST_RADAR_UI_MODEL, K.BOOST_RADAR_UI_MODEL_BOOST_BUTTON, K.BOOST_RADAR_UI_MODEL_ROAM_BUTTON)) {
            findClass(radarUiModel).hookConstructor(HookStage.AFTER) { param ->
                setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RADAR_UI_MODEL_BOOST_BUTTON), null) // boostButton
                setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RADAR_UI_MODEL_ROAM_BUTTON), null) // roamButton
            }
        } else logi("Radar boost button not in this Grindr version, skipping that part")

        findClass(fabUiModel).hookConstructor(HookStage.AFTER) { param ->
            setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_FAB_UI_MODEL_IS_VISIBLE), false) // isVisible
        }

        var rightNowFailed = false
        findClass(rightNowMicrosFabUiModel).hookConstructor(HookStage.AFTER) { param ->
            try {
                if (GrindrNames.has(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_BOOST_FAB_VISIBLE))
                    setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_BOOST_FAB_VISIBLE), false) // isBoostFabVisible
                // older Grindr: isClickEnabled; newer Grindr split it and only the boost half is turned off
                GrindrNames.firstResolved(
                    K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_CLICK_ENABLED,
                    K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_BOOST_FAB_CLICK_ENABLED
                )?.let { setObjectField(param.thisObject(), GrindrNames.name(it), false) } // isClickEnabled / isBoostFabClickEnabled
                setObjectField(param.thisObject(), GrindrNames.name(K.BOOST_RIGHT_NOW_MICROS_FAB_UI_MODEL_IS_FAB_VISIBLE), false) // isFabVisible
            } catch (e: Throwable) {
                if (!rightNowFailed) {
                    rightNowFailed = true
                    logw("Right Now button: could not hide it: ${e.message}")
                }
            }
        }

        // Newer Grindr turned the Store tab into "Store & Profile" (it holds your own profile now),
        // so the tab is only removed where the old Store route is found.
        if (hasAll(
                K.HOME_BOTTOM_NAVIGATION_UI_MODEL,
                K.CTOR_HOME_SCREEN_BOTTOM_NAVIGATION_UI_MODEL_ROUTES,
                K.HOME_BOTTOM_NAVIGATION_ROUTE_STORE
            )
        ) {
            val spvConstructor = findClass(smallPersistentVector).constructors[0]

    		findClass(navbarClass).hookConstructor(HookStage.BEFORE) { param ->
    			val routesIndex = GrindrNames.arg(K.CTOR_HOME_SCREEN_BOTTOM_NAVIGATION_UI_MODEL_ROUTES)
    			val routeList = param.args()[routesIndex] as List<*>
    			val storeRoute = GrindrNames.name(K.HOME_BOTTOM_NAVIGATION_ROUTE_STORE)
    			val newRouteArray =	routeList.filter { it?.javaClass?.simpleName != storeRoute }.toTypedArray()
    			val newRouteList = spvConstructor.newInstance(newRouteArray)

    			param.setArg(routesIndex, newRouteList)
    		}
        } else logi("Store tab is not removed on this Grindr version")

        if (GrindrNames.has(K.HOME_TOOLTIP_LAMBDA)) {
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
        } else logi("Boost restart animation not found in this Grindr version, skipping that part")

        hideStoreTabRows()
    }

    private fun hasAll(vararg keys: String): Boolean = keys.all { GrindrNames.has(it) }

    /**
     * Newer Grindr: the side menu is gone and its boost, roam and Right Now rows moved to the
     * "Store & Profile" tab. All three sit in one small model as fields Grindr itself allows to be
     * empty; emptying them hides the rows. Runs only when that model is found and looks as expected:
     * one constructor taking exactly the three row values, and three matching object fields.
     */
    private fun hideStoreTabRows() {
        if (!GrindrNames.has(K.BOOST_ON_DEMAND_ROWS_STATE)) return
        try {
            val rowsClass = findClass(GrindrNames.name(K.BOOST_ON_DEMAND_ROWS_STATE))
            val rowKeys = listOf(
                K.BOOST_ON_DEMAND_ROWS_STATE_BOOST,
                K.BOOST_ON_DEMAND_ROWS_STATE_ROAM,
                K.BOOST_ON_DEMAND_ROWS_STATE_RIGHT_NOW
            )
            if (!rowKeys.all { GrindrNames.has(it) }) {
                logi("Store tab rows: not all rows found in this Grindr version, skipping that part")
                return
            }
            val fields = rowKeys.map { key ->
                val name = GrindrNames.name(key)
                rowsClass.declaredFields.singleOrNull { it.name == name }
            }
            val constructors = rowsClass.declaredConstructors
            val ctorTypes = constructors.singleOrNull()?.parameterTypes
            val looksRight = fields.all { it != null && isRowField(it) } &&
                fields.map { it!!.name }.toSet().size == 3 &&
                ctorTypes != null && ctorTypes.size == 3 &&
                fields.all { field -> ctorTypes.all { it == field!!.type } }
            if (!looksRight) {
                logw("Store tab rows: the model does not look as expected, leaving it alone")
                return
            }
            val rowFields = fields.map { it!!.apply { isAccessible = true } }
            rowsClass.hookConstructor(HookStage.AFTER) { param ->
                try {
                    if (param.args().size != 3) return@hookConstructor
                    val rows = param.nullableThisObject() ?: return@hookConstructor
                    rowFields.forEach { it.set(rows, null) }
                } catch (e: Throwable) {
                    logw("Store tab rows: could not hide a row: ${e.message}")
                }
            }
        } catch (e: Throwable) {
            logw("Store tab rows: could not set up hiding: ${e.message}")
        }
    }

    private fun isRowField(field: Field): Boolean =
        !Modifier.isStatic(field.modifiers) && !field.type.isPrimitive
}