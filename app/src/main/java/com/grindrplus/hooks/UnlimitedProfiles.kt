package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.Utils.openProfile
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.utils.GrindrValues
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.callStaticMethod
import de.robv.android.xposed.XposedHelpers.getObjectField
import java.lang.reflect.Proxy

class UnlimitedProfiles : Hook(
    "Unlimited profiles",
    "Allow unlimited profiles"
) {
    private val function2 = "kotlin.jvm.functions.Function2"
    // Names are read when the hook starts: the name table may not be installed when the hook is created.
    private val onProfileClicked
        get() = GrindrNames.name(K.BROWSE_ON_PROFILE_CLICKED_LAMBDA) // search for 'com.grindrapp.android.ui.browse.ServerDrivenCascadeViewModel$onProfileClicked$1'
    private val profileWithPhoto get() = GrindrNames.name(K.PROFILE_PROFILE_WITH_PHOTO)
    private val serverDrivenCascadeCachedState get() = GrindrNames.name(K.CASCADE_CACHE_STATE)
    private val serverDrivenCascadeCachedProfile get() = GrindrNames.name(K.CASCADE_CACHED_PROFILE)
    private val profileTagCascadeFragment get() = GrindrNames.name(K.BROWSE_PROFILE_TAG_CASCADE_FRAGMENT)

    override fun init() {
        if (cascadeCacheKnown()) {
            findClass(serverDrivenCascadeCachedState)
                .hook(GrindrNames.name(K.CASCADE_CACHE_STATE_GET_ITEMS), HookStage.AFTER) { param ->
                    val items = (param.getResult() as List<*>).filter {
                        it?.javaClass?.name == serverDrivenCascadeCachedProfile
                    }

                    param.setResult(items)
                }
        } else {
            logi("Skipping the old profile grid cache: not in this Grindr version")
        }

        findClass(profileTagCascadeFragment) // search for 'new StringBuilder("cascadeClickEvent/position=");'
            .hook(GrindrNames.name(K.BROWSE_PROFILE_TAG_CASCADE_FRAGMENT_IS_PROFILE_CLICK_ALLOWED), HookStage.BEFORE) { param ->
                param.setResult(true)
            }

        if (cascadeCacheKnown()) {
            findClass(serverDrivenCascadeCachedProfile)
                .hook(GrindrNames.name(K.CASCADE_CACHED_PROFILE_GET_UPSELL_TYPE), HookStage.BEFORE) { param ->
                    param.setResult(null)
                }

            if (GrindrNames.has(K.CASCADE_CACHED_PROFILE_GET_IS_PARTIAL_PROFILE)) {
                findClass(serverDrivenCascadeCachedProfile)
                    .hook(GrindrNames.name(K.CASCADE_CACHED_PROFILE_GET_IS_PARTIAL_PROFILE), HookStage.BEFORE) { param ->
                        param.setResult(false)
                    }
            } else {
                logi("Skipping cached profile getIsPartialProfile: not in this Grindr version")
            }
            findClass(serverDrivenCascadeCachedProfile)
                .hook(GrindrNames.name(K.CASCADE_CACHED_PROFILE_IS_PARTIAL_PROFILE), HookStage.BEFORE) { param ->
                    param.setResult(false)
                }
        }

        if (GrindrNames.has(K.STORE_UPSELL_BOTTOM_BAR_VIEW_SHOW) && GrindrNames.has(K.STORE_UPSELL_BOTTOM_BAR_VIEW_SHOW_VIEW)) {
            findClass(GrindrNames.name(K.STORE_UPSELL_BOTTOM_BAR_VIEW))
                .hook(GrindrNames.name(K.STORE_UPSELL_BOTTOM_BAR_VIEW_SHOW), HookStage.BEFORE) { param ->
                    val view = param.arg<Any>(GrindrNames.arg(K.STORE_UPSELL_BOTTOM_BAR_VIEW_SHOW_VIEW))
                    callMethod(view, "setVisibility", 8)
                    param.setResult(null)
                }
        } else {
            logi("Skipping hiding the upgrade bar: not in this Grindr version")
        }

        if (profileListKnown()) {
            hookProfileList()
        } else {
            logi("Skipping the missing-profiles fix: not in this Grindr version")
        }

        if (listOf(
                K.BROWSE_ON_PROFILE_CLICKED_LAMBDA,
                K.CASCADE_CACHED_PROFILE_SIMPLE_NAME,
                K.CASCADE_CACHED_PROFILE_PROFILE_ID_LONG,
            ).all { GrindrNames.has(it) }
        ) {
            hookProfileClick()
        } else {
            logi("Skipping \"disable profile swipe\" on the old grid: not in this Grindr version")
        }

        if (listOf(
                K.BROWSE_NEW_GRID_FRAGMENT,
                K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE,
                K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE_PROFILE_ID,
                K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE_PROFILE_IDS,
            ).all { GrindrNames.has(it) }
        ) {
            hookNewGridProfileClick()
        } else {
            logi("Skipping \"disable profile swipe\" on the new grid: not available on this Grindr version")
        }
    }

    /** The old profile grid's cache classes and every member this hook uses on them. */
    private fun cascadeCacheKnown(): Boolean = listOf(
        K.CASCADE_CACHE_STATE,
        K.CASCADE_CACHE_STATE_GET_ITEMS,
        K.CASCADE_CACHED_PROFILE,
        K.CASCADE_CACHED_PROFILE_GET_UPSELL_TYPE,
        K.CASCADE_CACHED_PROFILE_IS_PARTIAL_PROFILE,
        K.CASCADE_CACHED_PROFILE_PROFILE_ID_LONG,
    ).all { GrindrNames.has(it) }

    /** Every name the missing-profiles fix uses (each profile timestamp through its setter or its field). */
    private fun profileListKnown(): Boolean =
        GrindrNames.firstResolved(K.PROFILE_PROFILE_SET_REMOTE_UPDATED_TIME, K.PROFILE_PROFILE_REMOTE_UPDATED_TIME) != null &&
            GrindrNames.firstResolved(K.PROFILE_PROFILE_SET_LOCAL_UPDATED_TIME, K.PROFILE_PROFILE_LOCAL_UPDATED_TIME) != null &&
            listOf(
                K.PROFILE_PROFILE,
                K.PROFILE_PROFILE_WITH_PHOTO,
                K.PROFILE_PROFILE_WITH_PHOTO_GET_PROFILE,
                K.PROFILE_PROFILE_GET_PROFILE_ID,
                K.PROFILE_PROFILE_SET_PROFILE_ID,
                K.PROFILE_PROFILE_REPO,
                K.PROFILE_PROFILE_REPO_GET_PROFILES_WITH_PHOTOS_FLOW,
                K.PROFILE_PROFILE_REPO_GET_PROFILES_WITH_PHOTOS_FLOW_PROFILE_IDS,
                K.LIB_KOTLINX_FLOW_KT,
                K.LIB_KOTLINX_FLOW_KT_MAP_LATEST,
            ).all { GrindrNames.has(it) }

    private fun hookProfileList() {
        val profileClass = findClass(GrindrNames.name(K.PROFILE_PROFILE))
        val profileWithPhotoClass = findClass(profileWithPhoto)
        val function2Class = findClass(function2)
        val flowKtClass = findClass(GrindrNames.name(K.LIB_KOTLINX_FLOW_KT))
        val profileRepoClass = findClass(GrindrNames.name(K.PROFILE_PROFILE_REPO))

        profileRepoClass.hook(GrindrNames.name(K.PROFILE_PROFILE_REPO_GET_PROFILES_WITH_PHOTOS_FLOW), HookStage.AFTER) { param ->
            val requestedProfileIds = param.arg<List<String>>(
                GrindrNames.arg(K.PROFILE_PROFILE_REPO_GET_PROFILES_WITH_PHOTOS_FLOW_PROFILE_IDS)
            )
            if (requestedProfileIds.isEmpty()) return@hook

            val originalFlow = param.getResult()
            val profileWithPhotoConstructor = profileWithPhotoClass
                .getConstructor(profileClass, List::class.java)
            val profileConstructor = profileClass.getConstructor()

            /** Adds placeholder entries for requested profiles the database doesn't have. */
            fun addMissingProfiles(input: Any?): Any? {
                @Suppress("UNCHECKED_CAST")
                val profilesWithPhoto = input as? List<Any> ?: return input

                if (requestedProfileIds.size > profilesWithPhoto.size) {
                    val profileIds = ArrayList<String>(profilesWithPhoto.size)

                    for (profileWithPhoto in profilesWithPhoto) {
                        val profile = callMethod(profileWithPhoto, GrindrNames.name(K.PROFILE_PROFILE_WITH_PHOTO_GET_PROFILE))
                        profileIds.add(callMethod(profile, GrindrNames.name(K.PROFILE_PROFILE_GET_PROFILE_ID)) as String)
                    }

                    val profileIdSet = profileIds.toHashSet()

                    val missingProfiles = ArrayList<Any>()
                    for (profileId in requestedProfileIds) {
                        if (profileId !in profileIdSet) {
                            val profile = profileConstructor.newInstance()
                            callMethod(profile, GrindrNames.name(K.PROFILE_PROFILE_SET_PROFILE_ID), profileId)
                            GrindrValues.write(
                                profile, K.PROFILE_PROFILE_SET_REMOTE_UPDATED_TIME,
                                K.PROFILE_PROFILE_REMOTE_UPDATED_TIME, 1L
                            )
                            GrindrValues.write(
                                profile, K.PROFILE_PROFILE_SET_LOCAL_UPDATED_TIME,
                                K.PROFILE_PROFILE_LOCAL_UPDATED_TIME, 0L
                            )
                            missingProfiles.add(
                                profileWithPhotoConstructor.newInstance(profile, emptyList<Any>())
                            )
                        }
                    }

                    if (missingProfiles.isNotEmpty()) {
                        val result = ArrayList<Any>(profilesWithPhoto.size + missingProfiles.size)
                        result.addAll(profilesWithPhoto)
                        result.addAll(missingProfiles)
                        return result
                    }
                }

                return profilesWithPhoto
            }

            val proxy = Proxy.newProxyInstance(
                GrindrPlus.classLoader,
                arrayOf(function2Class)
            ) { self, method, args ->
                when (method.name.takeIf { method.declaringClass == Any::class.java }) {
                    "equals" -> return@newProxyInstance self === args?.getOrNull(0)
                    "hashCode" -> return@newProxyInstance System.identityHashCode(self)
                    "toString" -> return@newProxyInstance "GrindrPlus profiles mapper"
                }
                // Anything going wrong here would be thrown into Grindr's flow: pass the list on unchanged.
                try {
                    addMissingProfiles(args?.getOrNull(0))
                } catch (t: Throwable) {
                    loge("Adding missing profiles failed: ${t.message}")
                    args?.getOrNull(0)
                }
            }

            val transformedFlow = callStaticMethod(
                flowKtClass, GrindrNames.name(K.LIB_KOTLINX_FLOW_KT_MAP_LATEST), originalFlow, proxy
            )
            param.setResult(transformedFlow)
        }
    }

    /** The new grid opens a profile together with the list you can swipe through: leave only that profile in it. */
    private fun hookNewGridProfileClick() {
        val idArg = GrindrNames.arg(K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE_PROFILE_ID)
        val listArg = GrindrNames.arg(K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE_PROFILE_IDS)
        findClass(GrindrNames.name(K.BROWSE_NEW_GRID_FRAGMENT))
            .hook(GrindrNames.name(K.BROWSE_NEW_GRID_FRAGMENT_OPEN_PROFILE), HookStage.BEFORE) { param ->
                if (!(Config.get("disable_profile_swipe", false) as Boolean)) return@hook
                // Another method may share the short name: only the one with these inputs is changed.
                val profileId = param.args().getOrNull(idArg) as? String ?: return@hook
                if (param.args().getOrNull(listArg) !is List<*>) return@hook
                param.setArg(listArg, arrayListOf(profileId))
            }
    }

    private fun hookProfileClick() {
        findClass(onProfileClicked).hook("invokeSuspend", HookStage.BEFORE) { param ->
            if (Config.get("disable_profile_swipe", false) as Boolean) {
                getObjectField(param.thisObject(), param.thisObject().javaClass.declaredFields
                    .firstOrNull { it.type.name.contains(GrindrNames.name(K.CASCADE_CACHED_PROFILE_SIMPLE_NAME)) }?.name
                )?.let { cachedProfile ->
                    runCatching { getObjectField(cachedProfile, GrindrNames.name(K.CASCADE_CACHED_PROFILE_PROFILE_ID_LONG)).toString() }
                        .onSuccess { profileId ->
                            openProfile(profileId)
                            param.setResult(null)
                        }
                        .onFailure { loge("Profile ID not found in cached profile") }
                }
            }
        }
    }
}