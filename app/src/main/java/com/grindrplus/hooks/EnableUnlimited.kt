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
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField

/**
 * Decides how the faked roles are kept out of Grindr's own roles header, without touching the shared roles field.
 * Pure (no Xposed), so it is unit-tested (RolesHeaderTest). The hook reads the request's current header and only
 * rewrites it when it is already there, so requests Grindr sends without the header are left alone.
 */
internal object RolesHeader {
    const val NAME = "L-Grindr-Roles"
    const val EMPTY = "[]"

    /** The value to set on the header, or null to leave the request as it is (header absent). */
    fun rewrittenValue(current: String?): String? = if (current != null) EMPTY else null

    /** The same choice over a header map, for tests: a present header becomes "[]", everything else is untouched. */
    fun apply(headers: Map<String, String>): Map<String, String> =
        rewrittenValue(headers[NAME])?.let { headers + (NAME to it) } ?: headers
}

/**
 * Set while Enable unlimited is running. The mod's own HTTP client (core/http/Interceptor.kt, owned by P1) reads
 * this so it can send empty roles where Grindr's roles getter is gone (26.28.0). On 26.0.1 the getter hook already
 * blanks the roles, so the mod's client never needs to consult this and 26.0.1 is unchanged.
 */
internal object EnableUnlimitedState {
    @Volatile
    var active = false
}

class EnableUnlimited : Hook(
    "Enable unlimited",
    "Enable Grindr Unlimited features"
) {
    private val profileViewState get() = GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE)
    private val profileModel get() = GrindrNames.name(K.PROFILE_PROFILE)
    private val tabLayoutClass = "com.google.android.material.tabs.TabLayout"

    // Grindr's okhttp Request.header(name) getter, read by the roles-header substitution (P7's network.json).
    private val okHttpRequestHeaderKey = "lib.okhttp.request.header"

    private val paywallUtils get() = GrindrNames.name(K.PAYWALL_UTILS) // search for 'app_restart_required'
    private val persistentAdBannerContainer get() = GrindrNames.name(K.ADS_PERSISTENT_BANNER_CONTAINER) // search for '(ComposeView) ViewBindings.findChildViewById(view,'
    private val subscribeToInterstitialsList get() = listOf(
        GrindrNames.name(K.ADS_CHAT_INTERSTITIALS_COLLECTOR) // search for 'com.grindrapp.android.chat.presentation.ui.ChatActivityV2$subscribeToInterstitialAds$1$1$1'
    )

    // Only the ViewBinding classes that this Grindr version has; a missing one is skipped, never crashed on.
    private val viewsToHide: Map<String, List<String>> get() = buildMap {
        putIfResolved(K.BINDING_PROFILE_TAG_CASCADE_FRAGMENT, listOf("upsell_bottom_bar")) // bind(...)ProfileTagCascadeFragmentBinding;
        putIfResolved(K.BINDING_CASCADE_FRAGMENT, listOf("upsell_bottom_bar", "shuffle_top_bar", "floating_rating_banner", "micros_fab", "right_now_progress_compose_view")) // bind(...)FragmentBrowseCascadeBinding;
        putIfResolved(K.BINDING_HOME_ACTIVITY, listOf("persistentAdBannerContainer")) // activity_home_content
        putIfResolved(K.BINDING_DRAWER_PROFILE_FRAGMENT, listOf("plans_title", "store_in_profile_drawer_card", "sideDrawerBoostContainer", "drawer_profile_offer_card")) // bind(...)DrawerProfileBinding;
        putIfResolved(K.BINDING_RADAR_FRAGMENT, listOf("micros_fab", "right_now_fabs_container")) // bind(...)FragmentRadarBinding;
    }

    private fun MutableMap<String, List<String>>.putIfResolved(key: String, ids: List<String>) {
        if (GrindrNames.has(key)) put(GrindrNames.name(key), ids)
    }

    override fun init() {
        // Tell the mod's own HTTP client that Enable unlimited is on (used only where Grindr's roles getter is gone).
        EnableUnlimitedState.active = true

        val userSessionClass = findClass(GrindrPlus.userSession)

        // Fake the account roles for the app's own feature gates. Bind the exact (java.util.List) overload so no
        // look-alike method is hooked (review fix M3).
        if (GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_UPDATED)) {
            val rolesUpdated = XposedHelpers.findMethodExactIfExists(
                userSessionClass, GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_UPDATED), List::class.java
            )
            if (rolesUpdated != null) {
                rolesUpdated.hook(HookStage.BEFORE) { param -> // search for 'Intrinsics.checkNotNullParameter(roles, "roles");'
                    val rolesIndex = GrindrNames.arg(K.USERSESSION_USER_SESSION_ROLES_UPDATED_ROLES)
                    @Suppress("UNCHECKED_CAST")
                    val roles = param.arg(rolesIndex) as List<String>
                    val allRoles = listOf(
                        "Plus",
                        "Xtra",
                        "Unlimited",
                        "Premium",
                        "Free_Plus",
//                      "Free_Xtra",
                        "Free_Unlimited",
                        "Free_Premium"
                    )
                    logi("received roles: $roles, replacing with $allRoles")
                    param.setArg(rolesIndex, allRoles)
                }
            } else {
                logi("Skipping roles faking: no roles-update method with a List input on this Grindr version")
            }
        }

        // Keep the faked roles out of Grindr's outgoing roles header.
        if (GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_STRING)) {
            // Older Grindr reads the roles text through a getter; returning "[]" there covers every sender (as today).
            userSessionClass.hook(
                GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING), HookStage.BEFORE
            ) { param ->
                param.setResult("[]")
            }
        } else {
            // Newer Grindr reads the roles field directly, so there is no getter to hook. Rewrite the header where
            // Grindr builds it, per request, on the calling thread, without touching the shared field (spec 2.9).
            plugRolesLeakAtAuthHeader()
        }

        val noInterstitialCreatedName =
            if (GrindrNames.has(K.ADS_INTERSTITIAL_EVENT_NO_INTERSTITIAL_CREATED)) GrindrNames.name(K.ADS_INTERSTITIAL_EVENT_NO_INTERSTITIAL_CREATED) else null
        if (noInterstitialCreatedName == null) {
            logi("Skipping 'no interstitial created' ad event check: not in this Grindr version")
        }
        if (GrindrNames.has(K.ADS_CHAT_INTERSTITIALS_COLLECTOR) && GrindrNames.has(K.ADS_INTERSTITIAL_EVENT_ON_INTERSTITIAL_DISMISSED)) {
            val onDismissedName = GrindrNames.name(K.ADS_INTERSTITIAL_EVENT_ON_INTERSTITIAL_DISMISSED)
            subscribeToInterstitialsList.forEach {
                findClass(it)
                    .hook("emit", HookStage.BEFORE) { param ->
                        val modelName = param.arg<Any>(0)::class.java.name
                        if ((noInterstitialCreatedName == null || !modelName.contains(noInterstitialCreatedName))
                            && !modelName.contains(onDismissedName)
                        ) {
                            param.setResult(null)
                        }
                    }
            }
        } else {
            logi("Skipping chat interstitial ad suppression: not in this Grindr version")
        }

        removeStoreTab()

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

        if (GrindrNames.has(K.ADS_PERSISTENT_BANNER_CONTAINER) && GrindrNames.has(K.ADS_PERSISTENT_BANNER_CONTAINER_BIND)) {
            findClass(persistentAdBannerContainer).hook(GrindrNames.name(K.ADS_PERSISTENT_BANNER_CONTAINER_BIND), HookStage.BEFORE) { param ->
                if (param.args().isNotEmpty()) {
                    val rootView = param.arg<View>(GrindrNames.arg(K.ADS_PERSISTENT_BANNER_CONTAINER_BIND_ROOT_VIEW))
                    hideViews(rootView, listOf("persistent_banner_ad_compose_view"))
                }
            }
        } else {
            logi("Skipping persistent ad banner hiding: not in this Grindr version")
        }

        if (!GrindrNames.has(K.PROFILE_PROFILE_COMPONENT60)) {
            logi("Skipping Profile isBlockable twin getter: not in this Grindr version")
        }
        setOfNotNull(
            if (GrindrNames.has(K.PROFILE_PROFILE_IS_BLOCKABLE)) GrindrNames.name(K.PROFILE_PROFILE_IS_BLOCKABLE) else null,
            if (GrindrNames.has(K.PROFILE_PROFILE_COMPONENT60)) GrindrNames.name(K.PROFILE_PROFILE_COMPONENT60) else null
        ).forEach {
            findClass(profileModel).hook(it, HookStage.BEFORE) { param ->
                param.setResult(true)
            }
        }

        hookPaywallLaunchers()

        // On newer Grindr the models always report "not paywalled", so there is nothing to override (section 2 item 1).
        if (GrindrNames.has(K.PROFILE_PROFILE_VIEW_STATE) && GrindrNames.has(K.PROFILE_PROFILE_VIEW_STATE_IS_CHAT_PAYWALLED)) {
            findClass(profileViewState).hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_IS_CHAT_PAYWALLED), HookStage.BEFORE) { param ->
                param.setResult(false)
            }
        } else {
            logi("Skipping chat-paywall override: not in this Grindr version")
        }
    }

    /**
     * Rewrites the L-Grindr-Roles header to "[]" on the request Grindr's own auth-header interceptor returns, per
     * request, on the calling thread. Only runs when the renamed okhttp pieces it needs are resolved; otherwise the
     * roles leak isn't plugged and Enable unlimited stays off on this version (a table-level choice, spec 2.9).
     */
    private fun plugRolesLeakAtAuthHeader() {
        val needed = listOf(
            K.HTTP_AUTH_HEADER_INTERCEPTOR,
            K.HTTP_AUTH_HEADER_INTERCEPTOR_ADD_HEADERS,
            okHttpRequestHeaderKey,
            K.LIB_OKHTTP_REQUEST_NEW_BUILDER,
            K.LIB_OKHTTP_REQUEST_BUILDER_HEADER,
            K.LIB_OKHTTP_REQUEST_BUILDER_BUILD
        )
        val missing = needed.filterNot { GrindrNames.has(it) }
        if (missing.isNotEmpty()) {
            logi("Roles header substitution unavailable on this Grindr version (missing: $missing); Enable unlimited stays off")
            return
        }

        val interceptor = findClass(GrindrNames.name(K.HTTP_AUTH_HEADER_INTERCEPTOR))
        val addHeaders = GrindrNames.name(K.HTTP_AUTH_HEADER_INTERCEPTOR_ADD_HEADERS)
        val readHeader = GrindrNames.name(okHttpRequestHeaderKey)
        val newBuilder = GrindrNames.name(K.LIB_OKHTTP_REQUEST_NEW_BUILDER)
        val builderHeader = GrindrNames.name(K.LIB_OKHTTP_REQUEST_BUILDER_HEADER)
        val builderBuild = GrindrNames.name(K.LIB_OKHTTP_REQUEST_BUILDER_BUILD)

        interceptor.hook(addHeaders, HookStage.AFTER) { param ->
            val request = param.getResult() ?: return@hook
            val current = runCatching { callMethod(request, readHeader, RolesHeader.NAME) as? String }.getOrNull()
            val replacement = RolesHeader.rewrittenValue(current) ?: return@hook
            runCatching {
                val builder = callMethod(request, newBuilder)
                callMethod(builder, builderHeader, RolesHeader.NAME, replacement)
                param.setResult(callMethod(builder, builderBuild))
            }.onFailure { loge("Failed to rewrite roles header: ${it.message}") }
        }
    }

    /**
     * Removes the Store tab. Identifies it by the label it carries, never by a hard-coded position (review fix M4),
     * so it can never remove the wrong tab on a version where the tab order differs.
     */
    private fun removeStoreTab() {
        findClass(tabLayoutClass).hook("addTab", HookStage.AFTER) { param ->
            val tab = param.arg<Any>(0)
            val label = runCatching { callMethod(tab, "getText") as? CharSequence }.getOrNull()
                ?.toString()?.trim()
            if (label != null && label.equals("Store", ignoreCase = true)) {
                val position = runCatching { getObjectField(tab, "position") as? Int }.getOrNull() ?: -1
                val tabView = getObjectField(tab, "view") as? View
                tabView?.let { view ->
                    (view.parent as? ViewGroup)?.removeView(view)
                    logi("Removed Store tab (label '$label', position $position)")
                }
            }
        }
    }

    private fun hookPaywallLaunchers() {
        if (!GrindrNames.has(K.PAYWALL_UTILS)) {
            logi("Skipping paywall dialogs: paywall utility class not found on this Grindr version")
            return
        }
        val paywall = paywallUtils

        if (GrindrNames.has(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE)) {
            findClass(paywall).hook(GrindrNames.name(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE), HookStage.BEFORE) { param ->
                val args = param.args()
                val upsellType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE_UPSELL_TYPE))?.toString() ?: "unknown"
                val startType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_GLOBAL_CHAT_STORE_START_TYPE))?.toString() ?: "unknown"
                val stackTrace = Thread.currentThread().stackTrace.dropWhile {
                    !it.toString().contains("LSPHooker") }.drop(1).joinToString("\n")
                val fullTrace = "=== PAYWALL: startGlobalChatStore ===\n" +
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
        }

        if (GrindrNames.has(K.PAYWALL_UTILS_START_STORE_ACTIVITY)) {
            findClass(paywall).hook(GrindrNames.name(K.PAYWALL_UTILS_START_STORE_ACTIVITY), HookStage.BEFORE) { param ->
                val args = param.args()
                val storeParams = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_STORE_ACTIVITY_STORE_PARAMS))?.toString() ?: "unknown"
                val upsellType = args.getOrNull(GrindrNames.arg(K.PAYWALL_UTILS_START_STORE_ACTIVITY_UPSELL_TYPE))?.toString() ?: "unknown"
                val stackTrace = Thread.currentThread().stackTrace.dropWhile {
                    !it.toString().contains("LSPHooker") }.drop(1).joinToString("\n")
                val fullTrace = "=== PAYWALL: startStoreActivity ===\n" +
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
