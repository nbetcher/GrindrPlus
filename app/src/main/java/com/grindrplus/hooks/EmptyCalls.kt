package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class EmptyCalls : Hook(
    "Video calls",
    "Allow video calls on empty chats"
) {
    private val individualChatNavViewModel get() = GrindrNames.name(K.CHAT_INDIVIDUAL_CHAT_NAV_VIEW_MODEL) // search for 'com.grindrapp.android.chat.presentation.viewmodel.IndividualChatNavViewModel', then go to the class mentioned in the invokeSuspend method.

    override fun init() {
        findClass(individualChatNavViewModel) // isTalkBefore()
            .hook(GrindrNames.name(K.CHAT_INDIVIDUAL_CHAT_NAV_VIEW_MODEL_IS_TALK_BEFORE), HookStage.BEFORE) { param ->
                param.setResult(true)
            }
    }
}