package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.RetrofitUtils.RETROFIT_NAME
import com.grindrplus.utils.RetrofitUtils.createServiceProxy
import com.grindrplus.utils.RetrofitUtils.findPOSTMethod
import com.grindrplus.utils.hook

class ProfileViews : Hook(
	"Profile views",
	"Don't let others know you viewed their profile"
) {
    private val profileRestService get() = GrindrNames.name(K.PROFILE_REST_SERVICE)
    private val blacklistedPaths = setOf(
        "v5/views/{profileId}"
    )

    override fun init() {
        val profileRestServiceClass = findClass(profileRestService)

        val blockedMethods =
            blacklistedPaths.mapNotNull { findPOSTMethod(profileRestServiceClass, it) }.toSet()
        if (blockedMethods.isEmpty()) {
            // Without this check an empty list would block every profile call.
            logw("Profile view call not found, profile views not hidden")
            return
        }

        findClass(RETROFIT_NAME).hook("create", HookStage.AFTER) { param ->
            val service = param.getResult()
            if (service != null && profileRestServiceClass.isAssignableFrom(service.javaClass)) {
                param.setResult(
                    createServiceProxy(
                        service,
                        profileRestServiceClass,
                        blockedMethods
                    )
                )
            }
        }
    }
}
