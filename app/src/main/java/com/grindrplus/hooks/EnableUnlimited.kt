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
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the faked roles out of Grindr's own roles header on versions where the roles getter is gone (26.28.0),
 * without touching the shared roles field and without any renamed okhttp name.
 *
 * The request's headers are found by SHAPE: the request holds exactly one field whose type holds exactly one
 * String[] instance field (okhttp keeps headers as one flat name/value array). If the roles header is in that array,
 * its value becomes "[]"; it is never added. Anything that doesn't fit that shape is left alone.
 *
 * Plain Java reflection, no Xposed types, so it is unit-tested (RolesHeaderTest).
 */
internal object RolesHeader {
    const val NAME = "L-Grindr-Roles"
    const val EMPTY = "[]"

    enum class Result { REWRITTEN, ABSENT, AMBIGUOUS }

    /** Where the name/value array lives: the request's headers field, then that object's String[] field. */
    class Shape(val headersField: Field, val arrayField: Field)

    private val shapes = ConcurrentHashMap<Class<*>, Optional<Shape>>()

    /** The headers shape of a request class, or null if there isn't exactly one candidate field and array. */
    fun shapeOf(requestClass: Class<*>): Shape? =
        shapes.getOrPut(requestClass) { Optional.ofNullable(findShape(requestClass)) }.orElse(null)

    private fun findShape(requestClass: Class<*>): Shape? {
        val candidates = instanceFields(requestClass)
            .filter { !it.type.isPrimitive && !it.type.isArray && stringArrayFields(it.type).size == 1 }
        if (candidates.size != 1) return null
        val headersField = candidates.single()
        val arrayField = stringArrayFields(headersField.type).single()
        headersField.isAccessible = true
        arrayField.isAccessible = true
        return Shape(headersField, arrayField)
    }

    private fun instanceFields(type: Class<*>): List<Field> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }

    private fun stringArrayFields(type: Class<*>): List<Field> =
        instanceFields(type).filter { it.type == Array<String>::class.java }

    /**
     * Rewrites the roles value in [request]'s own header array, in place. Only call this on a request object that
     * was just built for this one call. Never throws.
     */
    fun rewrite(request: Any?): Result = try {
        val shape = request?.let { shapeOf(it.javaClass) }
        val headers = shape?.headersField?.get(request)
        when {
            request == null -> Result.ABSENT
            shape == null -> Result.AMBIGUOUS
            headers == null -> Result.ABSENT
            else -> rewritePairs(shape.arrayField.get(headers) as? Array<*>)
        }
    } catch (t: Throwable) {
        Result.AMBIGUOUS
    }

    /** The array step: every pair whose name is the roles header (any case) gets the value "[]". */
    fun rewritePairs(namesAndValues: Array<*>?): Result {
        if (namesAndValues == null || namesAndValues.size % 2 != 0) return Result.AMBIGUOUS
        if (namesAndValues.any { it !is String }) return Result.AMBIGUOUS
        var found = false
        for (i in namesAndValues.indices step 2) {
            if ((namesAndValues[i] as String).equals(NAME, ignoreCase = true)) {
                java.lang.reflect.Array.set(namesAndValues, i + 1, EMPTY)
                found = true
            }
        }
        return if (found) Result.REWRITTEN else Result.ABSENT
    }
}

/**
 * Which tab the Store-tab removal takes out. 26.0.1 (the roles getter is present) keeps today's behaviour exactly:
 * the tab at position 4, whatever its label. Only where that getter is gone (26.28.0) is the tab picked by its
 * "Store" label instead. Plain Kotlin, so it is unit-tested (StoreTabTest).
 */
internal object StoreTab {
    const val OLD_POSITION = 4
    const val LABEL = "Store"

    fun shouldRemove(hasRolesGetter: Boolean, position: Int, label: CharSequence?): Boolean =
        if (hasRolesGetter) position == OLD_POSITION
        else label?.toString()?.trim()?.equals(LABEL, ignoreCase = true) == true
}

class EnableUnlimited : Hook(
    NAME,
    "Enable Grindr Unlimited features"
) {
    companion object {
        /** The hook's name; also its on/off key in the config (Config.isHookEnabled). */
        const val NAME = "Enable unlimited"
    }

    private val profileViewState get() = GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE)
    private val profileModel get() = GrindrNames.name(K.PROFILE_PROFILE)
    private val tabLayoutClass = "com.google.android.material.tabs.TabLayout"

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
        val userSessionClass = findClass(GrindrPlus.userSession)

        // Keep the faked roles out of Grindr's outgoing roles header. Done first: the roles are only faked when this
        // is in place, so the faked roles can never reach Grindr's servers through its own requests.
        val rolesHeaderCovered = if (GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_STRING)) {
            // Older Grindr reads the roles text through a getter; returning "[]" there covers every sender (as today).
            userSessionClass.hook(
                GrindrNames.name(K.USERSESSION_USER_SESSION_ROLES_STRING), HookStage.BEFORE
            ) { param ->
                param.setResult("[]")
            }
            true
        } else {
            // Newer Grindr reads the roles field directly, so there is no getter to hook. Rewrite the header on the
            // request Grindr's auth-header step returns, per request, without touching the shared field (spec 2.9).
            plugRolesLeakAtAuthHeader()
        }

        // Fake the account roles for the app's own feature gates. Bind the exact (java.util.List) overload so no
        // look-alike method is hooked (review fix M3).
        if (!rolesHeaderCovered) {
            logi("Skipping roles faking: the roles header could not be covered on this Grindr version")
        } else if (GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_UPDATED)) {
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
     * Sets the roles header to "[]" on the request Grindr's own auth-header step returns. On 26.28.0 that step
     * (umf.a) builds a brand-new request with a brand-new header array on every call, so changing that array in place
     * can't reach any other request and never touches the shared roles field. No okhttp method names are used: the
     * header array is found by shape (RolesHeader). Returns true only when the hook is in place.
     */
    private fun plugRolesLeakAtAuthHeader(): Boolean {
        if (!GrindrNames.has(K.HTTP_AUTH_HEADER_INTERCEPTOR) || !GrindrNames.has(K.HTTP_AUTH_HEADER_INTERCEPTOR_ADD_HEADERS)) {
            logi("Roles header fix unavailable: Grindr's auth-header step was not found on this version")
            return false
        }
        return try {
            val interceptor = findClass(GrindrNames.name(K.HTTP_AUTH_HEADER_INTERCEPTOR))
            val addHeaders = GrindrNames.name(K.HTTP_AUTH_HEADER_INTERCEPTOR_ADD_HEADERS)

            // The exact method: that name, one input, and it returns the same type it takes (a request in, a request out).
            val matches = interceptor.declaredMethods.filter {
                it.name == addHeaders && it.parameterTypes.size == 1 && it.returnType == it.parameterTypes[0]
            }
            if (matches.size != 1) {
                logi("Roles header fix unavailable: expected one request-in, request-out method '$addHeaders', found ${matches.size}")
                return false
            }
            val requestClass = matches.single().parameterTypes[0]
            if (GrindrNames.has(K.LIB_OKHTTP_REQUEST) && GrindrNames.name(K.LIB_OKHTTP_REQUEST) != requestClass.name) {
                logi("Roles header fix unavailable: the auth-header step does not take Grindr's request type")
                return false
            }
            if (RolesHeader.shapeOf(requestClass) == null) {
                logi("Roles header fix unavailable: the request's header list doesn't have the expected shape")
                return false
            }
            val method = XposedHelpers.findMethodExact(interceptor, addHeaders, requestClass)

            val warned = AtomicBoolean(false)
            method.hook(HookStage.AFTER) { param ->
                try {
                    val request = param.getResult() ?: return@hook
                    // Only ever change a request object built by this call, never the one passed in.
                    if (request === param.args().getOrNull(0)) {
                        if (warned.compareAndSet(false, true)) logi("Roles header left alone: the auth-header step returned its input")
                        return@hook
                    }
                    if (RolesHeader.rewrite(request) == RolesHeader.Result.AMBIGUOUS && warned.compareAndSet(false, true)) {
                        logi("Roles header left alone: a request's header list didn't have the expected shape")
                    }
                } catch (t: Throwable) {
                    if (warned.compareAndSet(false, true)) loge("Roles header fix failed: ${t.message}")
                }
            }
            true
        } catch (t: Throwable) {
            loge("Roles header fix could not be set up: ${t.message}")
            false
        }
    }

    /**
     * Removes the Store tab. On 26.0.1 (roles getter present) this is exactly the old behaviour: the tab at
     * position 4, unconditionally. Where the roles getter is gone (26.28.0) the tab is picked by its "Store" label
     * instead, so a different tab order can never remove the wrong tab (review fix M4). See StoreTab.
     */
    private fun removeStoreTab() {
        val hasRolesGetter = GrindrNames.has(K.USERSESSION_USER_SESSION_ROLES_STRING)
        findClass(tabLayoutClass).hook("addTab", HookStage.AFTER) { param ->
            val tab = param.arg<Any>(0)
            val position = getObjectField(tab, "position") as? Int ?: -1
            logd("Trying to add tab at position $position")
            val label = if (hasRolesGetter) null
                else runCatching { callMethod(tab, "getText") as? CharSequence }.getOrNull()
            if (StoreTab.shouldRemove(hasRolesGetter, position, label)) {
                val tabView = getObjectField(tab, "view") as? View
                tabView?.let { view ->
                    (view.parent as? ViewGroup)?.removeView(view)
                    logi("Removed tab '${StoreTab.LABEL}' at position $position")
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
