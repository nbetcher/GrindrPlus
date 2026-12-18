package com.grindrplus.hooks.notify

/** The permission kind Grindr passes to its "ask again?" check on newer builds (an enum constant). */
object PermissionKind {
    /** True only when [arg] is an enum constant named NOTIFICATIONS; anything else (null, text, numbers) is false. */
    fun isNotifications(arg: Any?): Boolean = (arg as? Enum<*>)?.name == "NOTIFICATIONS"
}
