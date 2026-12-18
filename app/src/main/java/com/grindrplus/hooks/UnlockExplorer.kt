package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class UnlockExplorer : Hook(
    "Unlock Explorer",
    "Unlock all profiles in Explorer"
) {
    override fun init() {
        // The quickbar-lock flag was redesigned out of newer Grindr: there is no getter and no label to hook, so
        // this feature only works where the old profile view state is still present.
        if (GrindrNames.has(K.PROFILE_PROFILE_VIEW_STATE) && GrindrNames.has(K.PROFILE_PROFILE_VIEW_STATE_GET_SHOULD_LOCK_QUICKBAR)) {
            findClass(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE))
                .hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_GET_SHOULD_LOCK_QUICKBAR), HookStage.BEFORE) { param ->
                    param.setResult(false)
                }
        } else {
            logi("Skipping Unlock Explorer: the quickbar-lock flag was redesigned out of this Grindr version")
        }
    }
    // Alternative methods
    // getNumOfFreeExploreChatsRemaining
    // numOfFreeExploreChatsRemaining
}
