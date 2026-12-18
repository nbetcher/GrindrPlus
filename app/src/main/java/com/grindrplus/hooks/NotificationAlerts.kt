package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.hooks.notify.PermissionKind
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class NotificationAlerts : Hook(
    "Notification Alerts",
    "Disable all Grindr warnings related to notifications"
) {
    private val notificationManager get() = GrindrNames.name(K.NOTIFICATIONS_REMINDER_MANAGER) // search for '0L, "notification_reminder_time"'

    override fun init() {
        if (GrindrNames.has(K.NOTIFICATIONS_REMINDER_MANAGER) &&
            GrindrNames.has(K.NOTIFICATIONS_REMINDER_MANAGER_SHOW_WARNING)) {
            findClass(notificationManager)
                .hook(GrindrNames.name(K.NOTIFICATIONS_REMINDER_MANAGER_SHOW_WARNING), HookStage.BEFORE) { param ->
                    param.setResult(null)
                }
        } else if (GrindrNames.has(K.NOTIFICATIONS_RE_PROMPT_CHECK) &&
            GrindrNames.has(K.NOTIFICATIONS_RE_PROMPT_CHECK_SHOULD_ASK)) {
            // Newer builds use one shared "allow this permission" sheet. Answer "don't ask again" only for
            // notifications; location and camera asks, and the first-time ask, are left alone.
            findClass(GrindrNames.name(K.NOTIFICATIONS_RE_PROMPT_CHECK))
                .hook(GrindrNames.name(K.NOTIFICATIONS_RE_PROMPT_CHECK_SHOULD_ASK), HookStage.BEFORE) { param ->
                    if (PermissionKind.isNotifications(param.args().firstOrNull())) {
                        param.setResult(java.lang.Boolean.FALSE)
                    }
                }
        } else {
            logi("Notification reminder not found in this Grindr version, skipping")
        }
    }
}
