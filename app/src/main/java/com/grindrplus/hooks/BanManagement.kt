package com.grindrplus.hooks

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.GrindrPlus.loadClass
import com.grindrplus.GrindrPlus.restartGrindr
import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.constants.GrindrApiError
import com.grindrplus.core.constants.GrindrApiError.Companion.getErrorDescription
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.ui.Utils.getId
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.getFailValue
import com.grindrplus.utils.RetrofitUtils.isFail
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import com.grindrplus.utils.withSuspendResult
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.getObjectField
import org.json.JSONObject

class BanManagement : Hook(
    NAME,
    "Provides comprehensive ban management tools (detailed ban info, etc.)"
) {
    companion object {
        /** The hook's name; also its on/off key in the config (Config.isHookEnabled). */
        const val NAME = "Ban management"

        /** True once Grindr really gets the device ID from the settings instead of the phone's. */
        @Volatile
        var deviceIdSpoofed = false
            private set
    }

    private val authServiceClass get() = GrindrNames.name(K.AUTH_SERVICE) // search for 'v3/users/password-validation'
    private val materialButton = "com.google.android.material.button.MaterialButton"
    private val bannedFragment get() = GrindrNames.name(K.BAN_BANNED_FRAGMENT)
    private val deviceUtility get() = GrindrNames.name(K.DEVICE_UTILITY) // search for 'Settings.Secure.getString(context.getContentResolver(), "android_id")' and 'profile_tag_search_history'
    private val bannedArgs get() = GrindrNames.name(K.BAN_BANNED_ARGS) // search for 'new StringBuilder("BannedArgs(bannedType=")'
    private var bannedInfo: JSONObject = JSONObject()

    override fun init() {
        val authService = findClass(authServiceClass)
        // 26.0.1: the login request's input number comes from the table. Newer builds (26.28.0) have no safe way to
        // find that number, so there the input whose class name holds the login-request name is used instead.
        val loginRequestIndex: Int? =
            if (GrindrNames.has(K.AUTH_SERVICE_LOGIN_EMAIL_REQUEST)) GrindrNames.arg(K.AUTH_SERVICE_LOGIN_EMAIL_REQUEST) else null

        RetrofitUtils.hookService(
            authService,
        ) { originalHandler, proxy, method, args ->
            val result = originalHandler.invoke(proxy, method, args)

            try {
                val loginRequestName = GrindrNames.name(K.AUTH_LOGIN_EMAIL_REQUEST)
                val isLogin = if (loginRequestIndex != null) {
                    args.size > loginRequestIndex && args[loginRequestIndex] != null &&
                            args[loginRequestIndex]!!::class.java.name.contains(loginRequestName)
                } else {
                    args.any { it != null && it::class.java.name.contains(loginRequestName) }
                }
                if (isLogin && result != null) {
                    withSuspendResult(args, result) { _, result ->
                        try {
                            handleLoginResult(result)
                        } catch (_: Throwable) {
                            // Ignore exceptions here
                        }

                        return@withSuspendResult result
                    }
                }
            } catch (t: Throwable) {
                // Never let the mod's extra work break Grindr's login call.
                loge("Error watching login result: ${t.message}")
            }

            result
        }

		// search for 'Settings.Secure.getString(context.getContentResolver(), "android_id");' in deviceUtility class
        deviceIdSpoofed = findClass(deviceUtility).hook(GrindrNames.name(K.DEVICE_UTILITY_ANDROID_ID), HookStage.AFTER) { param ->
            val androidId = Config.get("android_device_id", "") as String
            if (androidId.isNotEmpty()) {
                param.setResult(androidId)
            }
        }.isNotEmpty()

        findClass(bannedArgs).hookConstructor(HookStage.AFTER) { param ->
            val args = param.args()
            // Grindr also has an empty constructor that calls the full one with nothing in it.
            if (args.size < 7 || args.all { it == null }) return@hookConstructor
            val json = JSONObject()
            json.put("code", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_CODE)]?.toString())
            json.put("message", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_MESSAGE)])
            json.put("mail", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_MAIL)])
            json.put("phoneNumber", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_PHONE_NUMBER)])
            json.put("dialCode", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_DIAL_CODE)])
            json.put("isBanAutomated", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_IS_BAN_AUTOMATED)])
            json.put("subReason", args[GrindrNames.arg(K.CTOR_BANNED_ARGS_SUB_REASON)])
            bannedInfo = mergeBanInfo(bannedInfo, json)
        }

        findClass(bannedFragment)
            .hook("onViewCreated", HookStage.AFTER) { param ->
                try {
                    val view = param.args()[0] as View
                    val context = view.context

                    val manageSubscriptionId = getId("manage_subscription", "id", context)
                    val manageSubscriptionButton = view.findViewById<View>(manageSubscriptionId)

                    val buttonLayoutId = getId("layout_ban_screen_buttons", "id", context)
                    val buttonLayout = view.findViewById<LinearLayout>(buttonLayoutId)

                    if (manageSubscriptionButton != null && buttonLayout != null) {
                        val primaryButtonStyle = getId("PrimaryButton", "style", context)

                        val newButton = loadClass(materialButton).getDeclaredConstructor(
                            Context::class.java,
                            loadClass("android.util.AttributeSet"),
                            Int::class.java
                        ).newInstance(context, null, primaryButtonStyle) as View

                        safeCallMethod(newButton, "setLayoutParams", manageSubscriptionButton.layoutParams)
                        safeCallMethod(newButton, "setBackground", safeCallMethod(manageSubscriptionButton, "getBackground"))
                        safeCallMethod(newButton, "setTextColor", safeCallMethod(manageSubscriptionButton, "getTextColors"))
                        safeCallMethod(newButton, "setBackgroundTintList", safeCallMethod(manageSubscriptionButton, "getBackgroundTintList"))

                        try {
                            val horizontalPadding = safeCallMethod(manageSubscriptionButton, "getPaddingLeft") as? Int ?: dpToPx(context, 8)
                            val verticalPadding = dpToPx(context, 14)
                            safeCallMethod(newButton, "setPadding", horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
                        } catch (e: Throwable) {
                            loge("Error copying padding: ${e.message}")
                        }

                        safeCallMethod(newButton, "setCornerRadius", safeCallMethod(manageSubscriptionButton, "getCornerRadius"))
                        safeCallMethod(newButton, "setRippleColor", safeCallMethod(manageSubscriptionButton, "getRippleColor"))
                        safeCallMethod(newButton, "setStrokeColor", safeCallMethod(manageSubscriptionButton, "getStrokeColor"))
                        safeCallMethod(newButton, "setStrokeWidth", safeCallMethod(manageSubscriptionButton, "getStrokeWidth"))
                        safeCallMethod(newButton, "setElevation", safeCallMethod(manageSubscriptionButton, "getElevation"))

                        safeCallMethod(newButton, "setTextAlignment", safeCallMethod(manageSubscriptionButton, "getTextAlignment"))
                        safeCallMethod(newButton, "setGravity", safeCallMethod(manageSubscriptionButton, "getGravity"))
                        safeCallMethod(newButton, "setMinHeight", dpToPx(context, 38))
                        safeCallMethod(newButton, "setText", "Show Ban Details")

                        safeCallMethod(newButton, "setOnClickListener", View.OnClickListener {
                            if (bannedInfo.length() == 0) {
                                Toast.makeText(context, "No ban details available", Toast.LENGTH_SHORT).show()
                            } else {
                                createBanDetailsDialog(context, bannedInfo)
                            }
                        })

                        buttonLayout.addView(newButton)
                    }
                } catch (e: Throwable) {
                    loge("BannedFragment: Error in hook: ${e.message}")
                    Logger.writeRaw(e.stackTraceToString())
                }
            }
    }

    private fun handleLoginResult(result: Any) {
        // A new login attempt: nothing of an earlier ban may mix into its details.
        bannedInfo = JSONObject()
        if (result.isFail()) {
            val body = JSONObject(getObjectField(
                result.getFailValue(), GrindrNames.name(K.AUTH_LOGIN_FAIL_VALUE_ERROR_BODY)) as String)
            if (body.has("reason")) {
                logi("Intercepted a banned response!")
                bannedInfo = body
            } else {
                logw("User is not banned, but failed to login?")
            }
        } else {
            logd("User is not banned, login should be successful")
        }
    }

    private fun createBanDetailsDialog(context: Context, bannedInfo: JSONObject) {
        val message = StringBuilder()
        message.append("Your account has been banned from " +
                "Grindr and the server replied with the following information:\n\n")

        val mappings = mapOf(
            "code" to "Details",
            "message" to "Message",
            "profileId" to "Profile ID",
            "type" to "Type",
            "reason" to "Reason",
            "isBanAutomated" to "Automated Ban",
            "thirdPartyUserIdToShow" to "Third Party User ID",
            "subReason" to "Sub Reason",
            "mail" to "Mail",
            "phoneNumber" to "Phone Number",
            "dialCode" to "Dial Code"
        )

        val isDeviceBan = bannedInfo.optString("code", "").let { code ->
            code.isNotEmpty() && GrindrApiError.isErrorType(
                code.toIntOrNull() ?: code, GrindrApiError.ERR_DEVICE_BANNED)
        }

        mappings.forEach { (key, label) ->
            if (bannedInfo.has(key) && !bannedInfo.isNull(key)) {
                val value = when (key) {
                    "isBanAutomated" -> if (bannedInfo.getBoolean(key)) "Yes" else "No"
                    "code" -> {
                        val codeValue = bannedInfo.getString(key)
                        getErrorDescription(codeValue.toIntOrNull() ?: codeValue)
                    }
                    else -> bannedInfo.getString(key)
                }

                if (value != null && value.isNotEmpty() && value != "null") {
                    message.append("• $label: $value\n")
                }
            }
        }

        if (isDeviceBan) {
            message.append("\nYour device has been banned rather than just your account. " +
                    "This may or may not mean your account is also banned. " +
                    "You can bypass this restriction by generating different device information.")
        }

        val dialog = android.app.AlertDialog.Builder(GrindrPlus.currentActivity)
            .setTitle("Ban Details")
            .setMessage(message.toString())
            .setPositiveButton("OK") { dialog, _ -> dialog.dismiss() }

        if (isDeviceBan) {
            dialog.setNeutralButton("Generate New Device ID") { _, _ ->
                val uuid = java.util.UUID.randomUUID()
                val newDeviceId = uuid.toString().replace("-", "").substring(0, 16)
                Config.put("android_device_id", newDeviceId)
                restartGrindr(1500, "New device ID generated. Grindr will restart now.")
            }
        } else {
            dialog.setNeutralButton("Copy JSON") { _, _ ->
                copyToClipboard("Ban Details", bannedInfo.toString(2))
                Toast.makeText(
                    GrindrPlus.currentActivity,
                    "Ban details copied to clipboard",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        GrindrPlus.currentActivity?.runOnUiThread {
            dialog.create().show()
        }
    }

    private fun dpToPx(context: Context, dp: Int): Int {
        val density = context.resources.displayMetrics.density
        return (dp * density).toInt()
    }

    private fun safeCallMethod(obj: Any?, methodName: String, vararg args: Any?): Any? {
        if (obj == null) return null

        return try {
            XposedHelpers.callMethod(obj, methodName, *args)
        } catch (e: Throwable) { // Xposed reports a missing method as an Error
            loge("Failed to call method: $methodName: ${e.message}")
            null
        }
    }
}

/** The server's ban answer, completed with what the ban screen was opened with. The server's own values stay. */
internal fun mergeBanInfo(server: JSONObject, screen: JSONObject): JSONObject {
    val merged = JSONObject(server.toString())
    for (key in screen.keys()) {
        if (merged.isNull(key) && !screen.isNull(key)) merged.put(key, screen.get(key))
    }
    return merged
}
