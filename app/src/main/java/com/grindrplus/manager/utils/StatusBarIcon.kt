package com.grindrplus.manager.utils

import android.content.Context
import android.content.pm.PackageManager
import com.grindrplus.R

/** The icon of all GrindrPlus notifications. The manifest says which one it is. */
object StatusBarIcon {
    private const val MANIFEST_KEY = "com.grindrplus.status_bar_icon"

    /** Says nothing about GrindrPlus, for as long as the launcher shows the calculator. */
    private const val NEUTRAL = android.R.drawable.ic_dialog_info

    fun of(context: Context): Int = if (disguised(context)) NEUTRAL else fromManifest(context)

    private fun disguised(context: Context): Boolean =
        runCatching { AppIconManager(context).isDisguised() }.getOrDefault(false)

    private fun fromManifest(context: Context): Int = runCatching {
        context.packageManager
            .getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            .metaData.getInt(MANIFEST_KEY)
    }.getOrDefault(0).takeIf { it != 0 } ?: R.drawable.ic_stat_grindrplus
}
