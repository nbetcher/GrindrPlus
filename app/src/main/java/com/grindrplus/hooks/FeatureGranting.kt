package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.ui.Utils
import com.grindrplus.utils.Feature
import com.grindrplus.utils.FeatureManager
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField

class FeatureGranting : Hook(
    "Feature granting",
    "Grant all Grindr features"
) {
    // Names are read when a hook starts (not when the hook is created): the name table may not be installed yet.
    private val isFeatureFlagEnabled get() = GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED) // search for 'implements IsFeatureFlagEnabled {'
    private val featureModel get() = GrindrNames.name(K.USERSESSION_FEATURE)
    private val settingDistanceVisibilityViewModel
        get() = GrindrNames.name(K.SETTINGS_DISTANCE_UI_STATE) // search for 'UiState(distanceVisibility='
    private val alertParams get() = GrindrNames.name(K.ANDROIDX_ALERT_DIALOG_BUILDER_PARAMS) // search for 'AlertController.AlertParams' in androidx.appcompat.app.AlertDialog
    private val featureManager = FeatureManager()

    override fun init() {
        initFeatures()

		// search for 'Assignment.Flag'
        findClass(isFeatureFlagEnabled).hook(GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED_CHECK), HookStage.BEFORE) { param ->
            val flag = param.args()[GrindrNames.arg(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG)]
            val key = runCatching { callMethod(flag, GrindrNames.name(K.FEATURE_FLAGS_FLAG_GET_KEY)) as String }.getOrNull()
            val label = runCatching { callMethod(flag, "toString") as String }.getOrNull()
            val managed = listOfNotNull(key, label).firstOrNull { featureManager.isManaged(it) }

            if (managed != null) {
                param.setResult(featureManager.getForcedValue(managed))
            }
        }

        findClass(featureModel).hook(GrindrNames.name(K.USERSESSION_FEATURE_IS_GRANTED), HookStage.BEFORE) { param ->
            val disallowedFeatures = setOf("DisableScreenshot")
            val feature = callMethod(param.thisObject(), "toString") as String
            param.setResult(feature !in disallowedFeatures)
        }

        findClass(settingDistanceVisibilityViewModel)
            .hookConstructor(HookStage.BEFORE) { param ->
                param.setArg(GrindrNames.arg(K.CTOR_DISTANCE_UI_STATE_HIDE_PRECISE_DISTANCE), false) // hidePreciseDistance
            }

        listOf(
            Triple(K.UPSELL_UPSELLS_V8, K.UPSELL_UPSELLS_V8_GET_MPU_FREE, K.UPSELL_UPSELLS_V8_GET_MPU_XTRA),
            Triple(K.UPSELL_INSERTS, K.UPSELL_INSERTS_GET_MPU_FREE, K.UPSELL_INSERTS_GET_MPU_XTRA)
        ).forEach { (modelKey, mpuFreeKey, mpuXtraKey) ->
            findClass(GrindrNames.name(modelKey))
                .hook(GrindrNames.name(mpuFreeKey), HookStage.BEFORE) { param ->
                    param.setResult(0)
                }

            findClass(GrindrNames.name(modelKey))
                .hook(GrindrNames.name(mpuXtraKey), HookStage.BEFORE) { param ->
                    param.setResult(0)
                }
        }

        listOf(
            K.TAPS_TAP to K.TAPS_TAP_IS_VIEWABLE,
            K.TAPS_TAPS_INBOX_ENTITY to K.TAPS_TAPS_INBOX_ENTITY_IS_VIEWABLE
        ).forEach { (modelKey, isViewableKey) ->
            findClass(GrindrNames.name(modelKey)).hook(GrindrNames.name(isViewableKey), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        }

        val boostAlertStringId = Utils.getId(
            "incognito_while_boosting_confilct_warning_message",
            "string",
            GrindrPlus.context
        )

        val boostAlertString = GrindrPlus.context.resources.getString(boostAlertStringId)

        findClass("androidx.appcompat.app.AlertDialog\$Builder")
            .hook("show", HookStage.BEFORE) { param ->
                val builder = param.thisObject()
                val alertParams = getObjectField(builder, this@FeatureGranting.alertParams)
                val messageString = getObjectField(alertParams, "mMessage")

                if (messageString.equals(boostAlertString)) {
                    val dialog = callMethod(builder, "create")
                    val positiveButtonListener = getObjectField(alertParams, "mPositiveButtonListener")

                    val positiveButtonId = XposedHelpers.getStaticIntField(
                        findClass("android.content.DialogInterface"),
                        "BUTTON_POSITIVE"
                    )

                    callMethod(positiveButtonListener, "onClick", dialog, positiveButtonId)

                    param.setResult(dialog)
                }
        }
    }

    private fun initFeatures() {
        featureManager.loadFromDefinitions()
        featureManager.add(Feature("CookieTap", Config.get("enable_cookie_tap", false, true) as Boolean))
        featureManager.add(Feature("VipFlag", Config.get("enable_vip_flag", false, true) as Boolean))
        featureManager.add(Feature("enable-mutual-taps-no-paywall", !(Config.get("enable_interest_section", true, true) as Boolean)))
        featureManager.add(Feature("side-profile-link", Config.get("side_profile_link", false, true) as Boolean))
    }
}