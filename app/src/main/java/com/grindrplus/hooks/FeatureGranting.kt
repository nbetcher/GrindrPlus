package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.profile.ExplicitImagesSetting
import com.grindrplus.ui.Utils
import com.grindrplus.utils.Feature
import com.grindrplus.utils.FeatureManager
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField

/** True for the one flag the online indicator answers itself while it is switched on. */
internal fun leftToOnlineIndicator(flagKey: String?, indicatorOn: Boolean): Boolean =
    indicatorOn && flagKey == OnlineIndicator.ONLINE_UNTIL_FLAG

class FeatureGranting : Hook(
    NAME,
    "Grant all Grindr features"
) {
    companion object {
        /** The hook's name; also its on/off key in the config (Config.isHookEnabled). */
        const val NAME = "Feature granting"
    }

    // Names are read when a hook starts (not when the hook is created): the name table may not be installed yet.
    private val isFeatureFlagEnabled get() = GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED) // search for 'implements IsFeatureFlagEnabled {'
    private val featureModel get() = GrindrNames.name(K.USERSESSION_FEATURE)
    private val settingDistanceVisibilityViewModel
        get() = GrindrNames.name(K.SETTINGS_DISTANCE_UI_STATE) // search for 'UiState(distanceVisibility='
    private val alertParams get() = GrindrNames.name(K.ANDROIDX_ALERT_DIALOG_BUILDER_PARAMS) // search for 'AlertController.AlertParams' in androidx.appcompat.app.AlertDialog
    private val featureManager = FeatureManager()

    override fun init() {
        initFeatures()
        // The flags below include "ExplicitImages", which makes every profile page wait for the server.
        Guard.step("the explicit-images setting", ::logw) { ExplicitImagesSetting.start() }

        // search for 'Assignment.Flag'
        if (GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED) && GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED_CHECK)
            && GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG) && GrindrNames.has(K.FEATURE_FLAGS_FLAG_GET_KEY)) {
            val indicatorOn = Config.isHookEnabled(OnlineIndicator.NAME)
            findClass(isFeatureFlagEnabled).hook(GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED_CHECK), HookStage.BEFORE) { param ->
                val flag = param.args()[GrindrNames.arg(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG)]
                val key = runCatching { callMethod(flag, GrindrNames.name(K.FEATURE_FLAGS_FLAG_GET_KEY)) as String }.getOrNull()
                // The first answer wins, so an answer here would overrule the online indicator's duration.
                if (leftToOnlineIndicator(key, indicatorOn)) return@hook
                val label = runCatching { callMethod(flag, "toString") as String }.getOrNull()
                val managed = listOfNotNull(key, label).firstOrNull { featureManager.isManaged(it) }

                if (managed != null) {
                    param.setResult(featureManager.getForcedValue(managed))
                }
            }
        } else {
            logi("Skipping feature-flag forcing: the feature-flag check was redesigned on this Grindr version")
        }

        if (GrindrNames.has(K.USERSESSION_FEATURE) && GrindrNames.has(K.USERSESSION_FEATURE_IS_GRANTED)) {
            findClass(featureModel).hook(GrindrNames.name(K.USERSESSION_FEATURE_IS_GRANTED), HookStage.BEFORE) { param ->
                val disallowedFeatures = setOf("DisableScreenshot")
                val feature = callMethod(param.thisObject(), "toString") as String
                param.setResult(feature !in disallowedFeatures)
            }
        } else {
            logi("Skipping feature isGranted override: not in this Grindr version")
        }

        if (GrindrNames.has(K.SETTINGS_DISTANCE_UI_STATE) && GrindrNames.has(K.CTOR_DISTANCE_UI_STATE_HIDE_PRECISE_DISTANCE)) {
            findClass(settingDistanceVisibilityViewModel)
                .hookConstructor(HookStage.BEFORE) { param ->
                    param.setArg(GrindrNames.arg(K.CTOR_DISTANCE_UI_STATE_HIDE_PRECISE_DISTANCE), false) // hidePreciseDistance
                }
        }

        // No positions for the upgrade cards: with none Grindr shows no card (0 would put it first). Older Grindr has
        // getters to hook; newer Grindr dropped them and reads the field, so the field is overwritten after the model
        // is built (the model is a data class built through its constructor).
        listOf(
            MpuModel(K.UPSELL_UPSELLS_V8, K.UPSELL_UPSELLS_V8_GET_MPU_FREE, K.UPSELL_UPSELLS_V8_GET_MPU_XTRA, K.UPSELL_UPSELLS_V8_MPU_FREE, K.UPSELL_UPSELLS_V8_MPU_XTRA),
            MpuModel(K.UPSELL_INSERTS, K.UPSELL_INSERTS_GET_MPU_FREE, K.UPSELL_INSERTS_GET_MPU_XTRA, K.UPSELL_INSERTS_MPU_FREE, K.UPSELL_INSERTS_MPU_XTRA)
        ).forEach { m ->
            if (!GrindrNames.has(m.model)) return@forEach
            val cls = findClass(GrindrNames.name(m.model))
            clearMpu(cls, m.getFree, m.fieldFree)
            clearMpu(cls, m.getXtra, m.fieldXtra)
        }

        if (GrindrNames.has(K.TAPS_TAPS_INBOX_ENTITY) && GrindrNames.has(K.TAPS_TAPS_INBOX_ENTITY_IS_VIEWABLE)) {
            findClass(GrindrNames.name(K.TAPS_TAPS_INBOX_ENTITY)).hook(GrindrNames.name(K.TAPS_TAPS_INBOX_ENTITY_IS_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        }
        // Tap's own "viewable" getter is gone on newer Grindr and Tap is a stored model, so overwriting the field is
        // avoided there; the hook runs only where the getter still exists.
        if (GrindrNames.has(K.TAPS_TAP) && GrindrNames.has(K.TAPS_TAP_IS_VIEWABLE)) {
            findClass(GrindrNames.name(K.TAPS_TAP)).hook(GrindrNames.name(K.TAPS_TAP_IS_VIEWABLE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        } else {
            logi("Skipping Tap viewable override: no viewable getter on this Grindr version")
        }

        hookBoostConflictDialog()
    }

    private fun clearMpu(cls: Class<*>, getterKey: String, fieldKey: String) {
        when {
            GrindrNames.has(getterKey) -> // older Grindr: hook the getter
                cls.hook(GrindrNames.name(getterKey), HookStage.BEFORE) { param -> param.setResult(null) }
            GrindrNames.has(fieldKey) -> // newer Grindr: set the field after the model is constructed
                cls.hookConstructor(HookStage.AFTER) { param ->
                    runCatching { setObjectField(param.thisObject(), GrindrNames.name(fieldKey), null) }
                }
        }
    }

    /** Auto-confirms Grindr's "incognito while boosting" warning. Needs the renamed AlertDialog builder/params. */
    private fun hookBoostConflictDialog() {
        if (!GrindrNames.has(K.LIB_ANDROIDX_ALERT_DIALOG_BUILDER)
            || !GrindrNames.has(K.LIB_ANDROIDX_ALERT_DIALOG_BUILDER_SHOW)
            || !GrindrNames.has(K.ANDROIDX_ALERT_DIALOG_BUILDER_PARAMS)) {
            logi("Skipping boost-conflict dialog auto-confirm: the AlertDialog builder was renamed on this Grindr version")
            return
        }

        val boostAlertStringId = Utils.getId(
            "incognito_while_boosting_confilct_warning_message",
            "string",
            GrindrPlus.context
        )
        val boostAlertString = GrindrPlus.context.resources.getString(boostAlertStringId)

        findClass(GrindrNames.name(K.LIB_ANDROIDX_ALERT_DIALOG_BUILDER))
            .hook(GrindrNames.name(K.LIB_ANDROIDX_ALERT_DIALOG_BUILDER_SHOW), HookStage.BEFORE) { param ->
                val builder = param.thisObject()
                val alertParamsObj = getObjectField(builder, this@FeatureGranting.alertParams)
                val messageString = getObjectField(alertParamsObj, "mMessage")

                if (messageString.equals(boostAlertString)) {
                    val dialog = callMethod(builder, "create")
                    val positiveButtonListener = getObjectField(alertParamsObj, "mPositiveButtonListener")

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
        featureManager.add(Feature("side-profile-link", Config.get("side_profile_link", false, true) as Boolean))
    }

    private data class MpuModel(
        val model: String,
        val getFree: String,
        val getXtra: String,
        val fieldFree: String,
        val fieldXtra: String,
    )
}
