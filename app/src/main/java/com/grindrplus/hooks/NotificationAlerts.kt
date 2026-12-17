package com.grindrplus.hooks

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook

class NotificationAlerts : Hook(
    "Notification Alerts",
    "Disable all Grindr warnings related to notifications"
) {
    private val notificationManager get() = GrindrNames.name(K.NOTIFICATIONS_REMINDER_MANAGER) // search for '0L, "notification_reminder_time"'

    override fun init() {
        findClass(notificationManager)
            .hook(GrindrNames.name(K.NOTIFICATIONS_REMINDER_MANAGER_SHOW_WARNING), HookStage.BEFORE) { param ->
                param.setResult(null)
            }
    }
}