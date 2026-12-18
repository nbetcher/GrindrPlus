package com.grindrplus.hooks

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import com.grindrplus.GrindrPlus
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.ui.Utils.copyToClipboard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import de.robv.android.xposed.XposedHelpers.setObjectField

class EnableUnlimited : Hook(
    "Enable unlimited",
    "Enable Grindr Unlimited features"
) {
    private val profileViewState get() = GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE)
    private val profileModel get() = GrindrNames.name(K.PROFILE_PROFILE)
    private val tabLayoutClass = "com.google.android.material.tabs.TabLayout"

    private val paywallUtils get() = GrindrNames.name(K.PAYWALL_UTILS) // search for 'app_restart_required'
    private val persistentAdBannerContainer get() = GrindrNames.name(K.ADS_PERSISTENT_BANNER_CONTAINER) // search for '(ComposeView) ViewBindings.findChildViewById(view,'
    private val subscribeToInterstitialsList get() = listOf(
        GrindrNames.name(K.ADS_CHAT_INTERSTITIALS_COLLECTOR) // search for 'com.grindrapp.android.chat.presentation.ui.ChatActivityV2$subscribeToInterstitialAds$1$1$1'
    )
    private val viewsToHide get() = mapOf(
        GrindrNames.name(K.BINDING_PROFILE_TAG_CASCADE_FRAGMENT) to listOf("upsell_bottom_bar"), // search for 'bind(Landroid/view/View;)Lcom/grindrapp/android/databinding/ProfileTagCascadeFragmentBinding;'
        GrindrNames.name(K.BINDING_CASCADE_FRAGMENT) to listOf("upsell_bottom_bar", "shuffle_top_bar", "floating_rating_banner", "micros_fab", "right_now_progress_compose_view"), // search for '"bind(Landroid/view/View;)Lcom/grindrapp/android/databinding/FragmentBrowseCascadeBinding;"'
        GrindrNames.name(K.BINDING_HOME_ACTIVITY) to listOf("persistentAdBannerContainer"), // search for 'ViewBindings.findChildViewById(inflate, R.id.activity_home_content);'
        GrindrNames.name(K.BINDING_DRAWER_PROFILE_FRAGMENT) to listOf("plans_title", "store_in_profile_drawer_card", "sideDrawerBoostContainer", "drawer_profile_offer_card"), // search for '"bind(Landroid/view/View;)Lcom/grindrapp/android/databinding/DrawerProfileBinding;"'
        GrindrNames.name(K.BINDING_RADAR_FRAGMENT) to listOf("micros_fab", "right_now_fabs_container") // search for 'bind(Landroid/view/View;)Lcom/grindrapp/android/databinding/FragmentRadarBinding;'
    )

    override fun init() {
        val userSessionClass = findClass(GrindrPlus.userSession)
        userSessionClass.hook( // rolesUpdated()
			GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_UPDATED), HookStage.BEFORE // search for 'Intrinsics.checkNotNullParameter(roles, "roles");' in userSession
		) { param ->
			val rolesIndex = GrindrNames.arg(K.USERSESSION_USER_SESSION_ROLES_UPDATED_ROLES)
			val roles = param.arg(rolesIndex) as List<String>
			val allRoles = listOf(
				"Plus",
				"Xtra",
				"Unlimited",
				"Premium",
				"Free_Plus",
//				"Free_Xtra",
				"Free_Unlimited",
				"Free_Premium"
			)

			logi("received roles: $roles, replacing with $allRoles")

			param.setArg(rolesIndex, allRoles)
		}

		// prevent leak of faked roles into http headers
		// search for one line method returning an string in userSession
		userSessionClass.hook( // get roles list as string
			GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING), HookStage.BEFORE
		) { param ->
			param.setResult("[]")
		}

        val noInterstitialCreatedName =
            if (GrindrNames.has(K.ADS_INTERSTITIAL_EVENT_NO_INTERSTITIAL_CREATED)) GrindrNames.name(K.ADS_INTERSTITIAL_EVENT_NO_INTERSTITIAL_CREATED) else null
        if (noInterstitialCreatedName == null) {
            logi("Skipping 'no interstitial created' ad event check: not in this Grindr version")
        }
        subscribeToInterstitialsList.forEach {
            findClass(it)
                .hook("emit", HookStage.BEFORE) { param ->
                    val modelName = param.arg<Any>(0)::class.java.name
                    if ((noInterstitialCreatedName == null || !modelName.contains(noInterstitialCreatedName))
                        && !modelName.contains(GrindrNames.name(K.ADS_INTERSTITIAL_EVENT_ON_INTERSTITIAL_DISMISSED))
                    ) {
                        param.setResult(null)
                    }
                }
        }

        findClass(tabLayoutClass).hook("addTab", HookStage.AFTER) { param ->
            val blockedTabs = mapOf(
                4 to "Store"
            )

            val tab = param.arg<Any>(0)
            val position = getObjectField(tab, "position") as? Int ?: -1

            logd("Trying to add tab at position $position")

            if (position in blockedTabs.keys) {
                val tabName = blockedTabs[position] ?: "Unknown"

                val tabView = getObjectField(tab, "view") as? View
                tabView?.let { view ->
                    (view.parent as? ViewGroup)?.removeView(view)
                    logi("Removed tab '$tabName' at position $position")
                }
            }
        }

        viewsToHide.forEach { (className, viewIds) ->
            findClass(className).hook(
                "invoke", HookStage.AFTER
            ) { param ->
                if (param.args().isNotEmpty()) {
                    val rootView = param.arg<View>(0)
                    hideViews(rootView, viewIds)
                }
            }
        }

        findClass(persistentAdBannerContainer).hook(GrindrNames.name(K.ADS_PERSISTENT_BANNER_CONTAINER_BIND), HookStage.BEFORE) { param ->
            if (param.args().isNotEmpty()) {
                val rootView = param.arg<View>(GrindrNames.arg(K.ADS_PERSISTENT_BANNER_CONTAINER_BIND_ROOT_VIEW))
				// TODO validate change from persistent_banner_ad_container to persistent_banner_ad_compose_view
                hideViews(rootView, listOf("persistent_banner_ad_compose_view"))
            }
        }

        if (!GrindrNames.has(K.PROFILE_PROFILE_COMPONENT60)) {
            logi("Skipping Profile isBlockable twin getter: not in this Grindr version")
        }
        setOfNotNull(
            GrindrNames.name(K.PROFILE_PROFILE_IS_BLOCKABLE),
            if (GrindrNames.has(K.PROFILE_PROFILE_COMPONENT60)) GrindrNames.name(K.PROFILE_PROFILE_COMPONENT60) else null
        ).forEach {
            findClass(profileModel).hook(it, HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        }

        // startGlobalChatStore (method d) triggers when chat features hit a paywall
        findClass(paywallUtils).hook(GrindrNames.name(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE), HookStage.BEFORE) { param ->
            val args = param.args()
            val upsellType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE_UPSELL_TYPE))?.toString() ?: "unknown"
            val startType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE_START_TYPE))?.toString() ?: "unknown"
            val stackTrace = Thread.currentThread().stackTrace.dropWhile {
                !it.toString().contains("LSPHooker") }.drop(1).joinToString("\n")
            val fullTrace = "=== PAYWALL: startGlobalChatStore (method d) ===\n" +
                    "UpsellType: $upsellType\n" +
                    "StartType: $startType\n" +
                    "Args: ${args.mapIndexed { i, a -> "[$i] ${a?.javaClass?.name}: $a" }.joinToString("\n")}\n" +
                    "---\n$stackTrace"

            logi("Paywall intercepted (startGlobalChatStore): upsellType=$upsellType, startType=$startType")
            Logger.writeRaw(fullTrace)

            android.app.AlertDialog.Builder(GrindrPlus.currentActivity)
                .setTitle("Paywalled Feature Detected (Chat)")
                .setMessage(
                    "Method: startGlobalChatStore\n" +
                            "UpsellType: $upsellType\n" +
                            "StartType: $startType\n\n" +
                            "This feature is server-enforced and cannot be bypassed in this version.\n\n" +
                            "Copy the stack trace for debugging."
                )
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setCancelable(false)
                .setNegativeButton("Copy Stack Trace") { _, _ ->
                    copyToClipboard("Stack trace", fullTrace)
                }
                .setPositiveButton("Ok", null)
                .show()

            param.setResult(null)
        }

        // Hook startStoreActivity (method h) — the general paywall/store launcher
        // This fires when the "app restart required" dialog appears (album clicks, etc.)
        findClass(paywallUtils).hook(GrindrNames.name(K.PAYWALL_UTILS_START_STORE_ACTIVITY), HookStage.BEFORE) { param ->
            val args = param.args()
            val storeParams = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_STORE_ACTIVITY_STORE_PARAMS))?.toString() ?: "unknown"
            val upsellType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_STORE_ACTIVITY_UPSELL_TYPE))?.toString() ?: "unknown"
            val stackTrace = Thread.currentThread().stackTrace.dropWhile {
                !it.toString().contains("LSPHooker") }.drop(1).joinToString("\n")
            val fullTrace = "=== PAYWALL: startStoreActivity (method h) ===\n" +
                    "StoreEventParams: $storeParams\n" +
                    "UpsellType: $upsellType\n" +
                    "Args: ${args.mapIndexed { i, a -> "[$i] ${a?.javaClass?.name}: $a" }.joinToString("\n")}\n" +
                    "---\n$stackTrace"

            logi("Paywall intercepted (startStoreActivity): upsellType=$upsellType, params=$storeParams")
            Logger.writeRaw(fullTrace)

            android.app.AlertDialog.Builder(GrindrPlus.currentActivity)
                .setTitle("Paywalled Feature Detected (Store)")
                .setMessage(
                    "Method: startStoreActivity\n" +
                            "StoreEventParams: $storeParams\n" +
                            "UpsellType: $upsellType\n\n" +
                            "This feature is server-enforced and cannot be bypassed in this version.\n\n" +
                            "You can copy the stack trace below to help with troubleshooting."
                )
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setCancelable(false)
                .setNegativeButton("Copy Stack Trace") { _, _ ->
                    copyToClipboard("Stack trace", fullTrace)
                }
                .setPositiveButton("Ok", null)
                .show()

            param.setResult(null)
        }

        findClass(profileViewState).hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_IS_CHAT_PAYWALLED), HookStage.BEFORE) { param ->
            param.setResult(false)
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun hideViews(rootView: View, viewIds: List<String>) {
        viewIds.forEach { viewId ->
            try {
                val id = rootView.resources.getIdentifier(
                    viewId, "id", "com.grindrapp.android")
                if (id > 0) {
                    val view = rootView.findViewById<View>(id)
                    if (view != null) {
                        logd("View with ID: $viewId found and will be hidden")
                        val params = view.layoutParams
                        params.height = 0
                        view.layoutParams = params
                        view.visibility = View.GONE
                    }
                } else {
                    logd("View with ID: $viewId not found")
                }
            } catch (e: Exception) {
                loge("Error hiding view with ID: $viewId: ${e.message}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }
    }
}