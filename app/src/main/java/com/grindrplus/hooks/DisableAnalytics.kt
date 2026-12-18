package com.grindrplus.hooks

import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class DisableAnalytics : Hook(
    "Disable analytics",
    "Disable Grindr analytics (data collection)"
) {
    private val log = { message: String -> Logger.i(message, LogSource.HOOK) }

    override fun init() {
        // Each SDK is switched off on its own: one that a newer Grindr no longer ships by that name is logged
        // and skipped, and the others still apply. 26.0.1 has them all, so nothing changes there.

        // Braze
        Guard.step("Braze", log) {
            findClass("com.braze.Braze\$Companion")
                // See https://braze-inc.github.io/braze-android-sdk/kdoc/braze-android-sdk/com.braze/-braze/-companion/outbound-network-requests-offline.html
                // Investigate switching to https://braze-inc.github.io/braze-android-sdk/kdoc/braze-android-sdk/com.braze/-braze/-companion/enable-mock-network-requests-and-drop-events-mode.html
                .hook("setOutboundNetworkRequestsOffline", HookStage.BEFORE) {
                    param -> param.setArg(0, true)
                }
        }

        // Digital Turbine
        Guard.step("Digital Turbine", log) {
            findClass(GrindrNames.name(K.THIRD_PARTY_FYBER_NETWORK))
                .hook(GrindrNames.name(K.THIRD_PARTY_FYBER_NETWORK_SEND), HookStage.BEFORE) {
                    param -> param.setResult(null)
                }
        }

        // Google Analytics
        Guard.step("Google Analytics", log) {
            findClass("com.google.firebase.analytics.FirebaseAnalytics")
                .hook("setAnalyticsCollectionEnabled", HookStage.BEFORE) { param ->
                    param.setArg(0, false)
                }
        }

        // Google Crashlytics
        Guard.step("Google Crashlytics", log) {
            findClass("com.google.firebase.crashlytics.FirebaseCrashlytics")
                .hook("setCrashlyticsCollectionEnabled", HookStage.BEFORE) { param ->
                    param.setArg(0, false)
                }
        }

        // Ironsource
        Guard.step("Ironsource", log) {
            findClass("com.ironsource.mediationsdk.server.ServerURL")
                .hook("getRequestURL", HookStage.BEFORE) {
                    param -> param.setResult(null)
                }
        }

        // Liftoff (Vungle)
        Guard.step("Liftoff (Vungle)", log) {
            findClass("com.vungle.ads.internal.network.VungleApiClient")
                .hook("config", HookStage.BEFORE) {
                    param -> param.setResult(null)
                }
        }

        // Unity
        Guard.step("Unity", log) {
            findClass("com.unity3d.services.ads.UnityAdsImplementation")
                .hook("getInstance", HookStage.BEFORE) {
                    param -> param.setResult(null)
                }
        }
    }
}
