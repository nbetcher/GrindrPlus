package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class UnlockExplorer : Hook(
    "Unlock Explorer",
    "Unlock all profiles in Explorer"
) {
    override fun init() {
        findClass(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE))
            .hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_STATE_GET_SHOULD_LOCK_QUICKBAR), HookStage.BEFORE) { param ->
                param.setResult(false)
            }
    }
    // Alternative methods
    // getNumOfFreeExploreChatsRemaining
    // numOfFreeExploreChatsRemaining
}