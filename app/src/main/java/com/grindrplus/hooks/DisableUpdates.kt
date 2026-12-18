package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.logi
import com.grindrplus.core.loge
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.setObjectField
import com.grindrplus.core.Config

class DisableUpdates : Hook(
    "Disable updates",
    "Disable forced updates"
) {

    // Play Core's update info (com.google.android.play.core.appupdate.AppUpdateInfo on 26.0.1, renamed on newer builds)
    private val appUpdateInfo get() = GrindrNames.name(K.LIB_PLAY_CORE_APP_UPDATE_INFO)
    private val appUpdateZzm get() = GrindrNames.name(K.THIRD_PARTY_PLAY_CORE_APP_UPDATE_SERVICE) // search for 'requestUpdateInfo(%s)'
	private val appUpgradeManager get() = GrindrNames.name(K.UPDATE_APP_UPGRADE_MANAGER) // search for 'Uri.parse("market://details?id=com.grindrapp.android");'
    private val appConfiguration get() = GrindrNames.name(K.CONFIG_APP_CONFIGURATION)
    private var versionCode: Int = 0
    private var versionName: String = ""

    override fun init() {
        // Newer builds read this value straight from a field, so there is no method to hook there. Blocking the
        // update-info request below already keeps the update screen away, so that part is simply skipped.
        if (GrindrNames.has(K.LIB_PLAY_CORE_APP_UPDATE_INFO_UPDATE_AVAILABILITY)) {
            findClass(appUpdateInfo)
                .hook(GrindrNames.name(K.LIB_PLAY_CORE_APP_UPDATE_INFO_UPDATE_AVAILABILITY), HookStage.BEFORE) { param ->
                    param.setResult(1)
                }
        } else {
            logi("Update check value not found in this Grindr version, skipping that part")
        }

        findClass(appUpdateInfo)
            .hook(GrindrNames.name(K.LIB_PLAY_CORE_APP_UPDATE_INFO_IS_UPDATE_TYPE_ALLOWED), HookStage.BEFORE) { param ->
                param.setResult(false)
            }

        // The "old version" dialog: hooked only when both names are known; a missing name never switches off the rest.
        if (GrindrNames.has(K.UPDATE_APP_UPGRADE_MANAGER) &&
            GrindrNames.has(K.UPDATE_APP_UPGRADE_MANAGER_SHOW_DEPRECATED_VERSION_DIALOG)) {
            findClass(appUpgradeManager) // showDeprecatedVersionDialog()
                // search for '.setMessage(R.string.deprecation_message);'
                .hook(GrindrNames.name(K.UPDATE_APP_UPGRADE_MANAGER_SHOW_DEPRECATED_VERSION_DIALOG), HookStage.BEFORE) { param ->
                    param.setResult(null)
                }
        } else {
            logi("Old version dialog not found in this Grindr version, skipping that part")
        }

        findClass(appUpdateZzm) // requestUpdateInfo()
            .hook(GrindrNames.name(K.THIRD_PARTY_PLAY_CORE_APP_UPDATE_SERVICE_REQUEST_UPDATE_INFO), HookStage.BEFORE) { param ->
                param.setResult(null)
            }

        readConfigAndUpdate()
    }

    private fun readConfigAndUpdate() {
        val spoofedName = (Config.get("spoofed_version_name", "26.9.1") as String).trim()
        val spoofedCodeStr = Config.get("spoofed_version_code", "163471") as String
        val spoofedCode = spoofedCodeStr.trim().toIntOrNull() ?: 0

        if (spoofedName.isNotEmpty() && spoofedCode > 0) {
            versionName = spoofedName
            versionCode = spoofedCode
            updateVersionInfo()
        }
    }

    private fun updateVersionInfo() {
        val currentVersion = GrindrPlus.context.packageManager.getPackageInfo(
            GrindrPlus.context.packageName,
            0
        ).versionName.toString()

        val comparison = VersionNames.compare(versionName, currentVersion)
        if (comparison == null) {
            logw("Version name not understood (spoofed \"$versionName\", installed \"$currentVersion\"), not spoofing the version")
            return
        }

        if (comparison > 0) {
            findClass(appConfiguration).hookConstructor(HookStage.AFTER) { param ->
                setObjectField(param.thisObject(), GrindrNames.name(K.CONFIG_APP_CONFIGURATION_APP_VERSION), "$versionName.$versionCode")
            }

            findClass(GrindrPlus.userAgent).hookConstructor(HookStage.AFTER) { param ->
                param.thisObject().javaClass.declaredFields.forEach { field ->
                    field.isAccessible = true
                    val value = field.get(param.thisObject())
                    if (value is String && value.startsWith("grindr3/")) {
                        field.set(param.thisObject(), "grindr3/$versionName.$versionCode;$versionCode;")
                        return@forEach
                    }
                }
            }
        } else {
            logd("Current version is up-to-date: $versionName ($versionCode)")
        }
    }
}

/** Dotted version names such as "26.9.1". */
internal object VersionNames {
    /** The numbers of a version name, or null when any part isn't a number. */
    fun parse(version: String): List<Int>? {
        val parts = version.trim().split(".").map { it.trim().toIntOrNull() ?: return null }
        return parts.takeIf { it.isNotEmpty() }
    }

    /** Like [Comparable.compareTo]; null when either name isn't plain dotted numbers. */
    fun compare(v1: String, v2: String): Int? {
        val parts1 = parse(v1) ?: return null
        val parts2 = parse(v2) ?: return null
        val maxLength = maxOf(parts1.size, parts2.size)

        for (i in 0 until maxLength) {
            val part1 = if (i < parts1.size) parts1[i] else 0
            val part2 = if (i < parts2.size) parts2[i] else 0
            if (part1 != part2) return part1.compareTo(part2)
        }
        return 0
    }
}
