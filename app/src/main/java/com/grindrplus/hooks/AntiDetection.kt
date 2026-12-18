package com.grindrplus.hooks

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor

class AntiDetection : Hook(
    "Anti Detection",
    "Hides root, emulator, and environment detections"
) {
	private val appLovinSdkClass = "com.applovin.sdk.AppLovinSdkUtils"
	private val pubnativeUtils = "net.pubnative.lite.sdk.vpaid.utils.Utils"
	private val facebookAppEventClass = "com.facebook.appevents.internal.AppEventUtility"
    private val devicePropertiesCollector = "siftscience.android.DevicePropertiesCollector"
    private val commonUtils = "com.google.firebase.crashlytics.internal.common.CommonUtils"
    private val crashlyticsOsData = "com.google.firebase.crashlytics.internal.model.AutoValue_StaticSessionData_OsData"
	private val crashlyticsDeviceData = "com.google.firebase.crashlytics.internal.model.AutoValue_StaticSessionData_DeviceData"

    private val log = { message: String -> Logger.i(message, LogSource.HOOK) }

    override fun init() {
        // Each SDK lookup is wrapped on its own: an emulator/root check that a newer Grindr no longer ships
        // by that name is logged and skipped, and the rest still apply. 26.0.1 has them all, so it is unchanged.
        Guard.step("$appLovinSdkClass#isEmulator", log) {
            findClass(appLovinSdkClass)
                .hook("isEmulator", HookStage.AFTER) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$pubnativeUtils#isEmulator", log) {
            findClass(pubnativeUtils)
                .hook("isEmulator", HookStage.AFTER) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$facebookAppEventClass#isEmulator", log) {
            findClass(facebookAppEventClass)
                .hook("isEmulator", HookStage.AFTER) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$commonUtils#isRooted", log) {
            findClass(commonUtils)
                .hook("isRooted", HookStage.BEFORE) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$commonUtils#isEmulator", log) {
            findClass(commonUtils)
                .hook("isEmulator", HookStage.BEFORE) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$commonUtils#isAppDebuggable", log) {
            findClass(commonUtils)
                .hook("isAppDebuggable", HookStage.BEFORE) { param ->
                    param.setResult(false)
                }
        }

        Guard.step("$devicePropertiesCollector#existingRWPaths", log) {
            findClass(devicePropertiesCollector)
                .hook("existingRWPaths", HookStage.BEFORE) { param ->
                    param.setResult(emptyList<String>())
                }
        }

        Guard.step("$devicePropertiesCollector#existingRootFiles", log) {
            findClass(devicePropertiesCollector)
                .hook("existingRootFiles", HookStage.BEFORE) { param ->
                    param.setResult(emptyList<String>())
                }
        }

        Guard.step("$devicePropertiesCollector#existingRootPackages", log) {
            findClass(devicePropertiesCollector)
                .hook("existingRootPackages", HookStage.BEFORE) { param ->
                    param.setResult(emptyList<String>())
                }
        }

        Guard.step("$devicePropertiesCollector#existingDangerousProperties", log) {
            findClass(devicePropertiesCollector)
                .hook("existingDangerousProperties", HookStage.BEFORE) { param ->
                    param.setResult(emptyList<String>())
                }
        }

        Guard.step("$crashlyticsOsData#<init>", log) {
            findClass(crashlyticsOsData)
                .hookConstructor(HookStage.BEFORE) { param ->
                    param.setArg(2, false) // search for 'this.isRooted = ' in constructor
                }
        }

        Guard.step("$crashlyticsDeviceData#<init>", log) {
            findClass(crashlyticsDeviceData)
                .hookConstructor(HookStage.BEFORE) { param ->
                    param.setArg(5, false) // search for 'this.isEmulator = ' in constructor
                }
        }
    }
}