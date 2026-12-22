package com.grindrplus.manager.utils

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import com.grindrplus.bridge.BridgeService
import com.grindrplus.bridge.ServiceKeeper
import com.grindrplus.core.Config
import timber.log.Timber

/** Switches between the normal launcher entry and the disguised one. */
class AppIconManager(private val context: Context) {
    private val packageManager = context.packageManager
    private val normalEntry = ComponentName(context, "com.grindrplus.manager.MainActivity")
    private val disguisedEntry = ComponentName(context, "com.grindrplus.manager.MainActivityAlias")

    /** True when the launcher shows the disguised icon. */
    fun isDisguised(): Boolean =
        packageManager.getComponentEnabledSetting(disguisedEntry) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /**
     * Makes the launcher icon fit the setting, and says so when it had to change. Returns false
     * when that failed. Call it last and on the main thread: turning the disguise on makes
     * Android close the open screen.
     */
    fun matchSetting(discreet: Boolean): Boolean {
        val normalOff = packageManager.getComponentEnabledSetting(normalEntry) ==
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (isDisguised() == discreet && normalOff == discreet) return true

        if (!changeAppIcon(discreet)) return false
        // An imported file or a backup can turn the disguise on too: the next start must show how
        // to get back in, also to someone who never saw the code.
        if (discreet) Config.put("calculator_first_launch", true)
        Toast.makeText(
            context.applicationContext,
            "App icon changed. It may take a moment to update.",
            Toast.LENGTH_LONG
        ).show()
        return true
    }

    private fun changeAppIcon(discreet: Boolean): Boolean = try {
        // The wanted entry first, so there is never a moment without any icon.
        setEnabled(if (discreet) disguisedEntry else normalEntry, true)
        setEnabled(if (discreet) normalEntry else disguisedEntry, false)
        // Posts the permanent notification again, now with the name that fits the icon.
        if (BridgeService.isInForeground) ServiceKeeper.start(context)
        true
    } catch (e: Exception) {
        Timber.e(e, "Failed to change app icon")
        false
    }

    private fun setEnabled(entry: ComponentName, enabled: Boolean) {
        packageManager.setComponentEnabledSetting(
            entry,
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }
}
