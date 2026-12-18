package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.calls.CallerCheck
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class EmptyCalls : Hook(
    "Video calls",
    "Allow video calls on empty chats"
) {
    private val individualChatNavViewModel get() = GrindrNames.name(K.CHAT_INDIVIDUAL_CHAT_NAV_VIEW_MODEL) // search for 'com.grindrapp.android.chat.presentation.viewmodel.IndividualChatNavViewModel', then go to the class mentioned in the invokeSuspend method.

    override fun init() {
        if (GrindrNames.has(K.CHAT_INDIVIDUAL_CHAT_NAV_VIEW_MODEL_IS_TALK_BEFORE)) {
            findClass(individualChatNavViewModel) // isTalkBefore()
                .hook(GrindrNames.name(K.CHAT_INDIVIDUAL_CHAT_NAV_VIEW_MODEL_IS_TALK_BEFORE), HookStage.BEFORE) { param ->
                    param.setResult(true)
                }
            return
        }

        // Newer Grindr: the "have you both chatted?" check is a small helper that the call button's job calls.
        if (!GrindrNames.has(K.CHAT_VIDEO_CALL_CHAT_CHECK) || !GrindrNames.has(K.CHAT_VIDEO_CALL_CHAT_CHECK_HAS_CHATTED)
            || !GrindrNames.has(K.CHAT_VIDEO_CALL_LAUNCHER)) {
            logi("Skipping video calls on empty chats: the chat check was not found on this Grindr version")
            return
        }
        val check = GrindrNames.name(K.CHAT_VIDEO_CALL_CHAT_CHECK)
        val launcher = GrindrNames.name(K.CHAT_VIDEO_CALL_LAUNCHER)
        var failed = false
        findClass(check).hook(GrindrNames.name(K.CHAT_VIDEO_CALL_CHAT_CHECK_HAS_CHATTED), HookStage.BEFORE) { param ->
            try {
                // Only the check itself is answered (another method may share its short name).
                if (!param.returns(Any::class.java)) return@hook
                // The same check also decides when Grindr shows its own in-chat call prompt; only the call
                // button's answer is changed, so that prompt stays as Grindr has it.
                if (CallerCheck.nearestGrindrCaller(skip = check) == launcher) param.setResult(java.lang.Boolean.TRUE)
            } catch (e: Throwable) {
                if (!failed) {
                    failed = true
                    logw("Video calls on empty chats: could not check who asked, so Grindr's answer stays (${e.message})")
                }
            }
        }
    }
}
