package com.grindrplus.hooks

import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.ui.Utils.getId
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.getObjectField

class QuickBlock : Hook(
    "Quick block",
    "Ability to block users quickly"
) {
    private val blockViewModel = "gc0.b" // search for '("STATUS_BLOCK_DIALOG_SHOWN", 1)'
    private val profileViewHolder = "com.grindrapp.android.ui.profileV2.g" // search for 'com.grindrapp.android.ui.profileV2.ProfileViewHolder$onBind$3'

    override fun init() {
        findClass(profileViewHolder).hook("y", HookStage.AFTER) { param ->
            val arg0 = param.arg(0) as Any
            val profileId = param.args().getOrNull(1) ?: return@hook
            val viewBinding = getObjectField(arg0, "b")
            val profileToolbar = getObjectField(viewBinding, "p")
            val toolbarMenu = callMethod(profileToolbar, "getMenu") as Menu
            val menuActions = getId("menu_actions", "id", GrindrPlus.context)
            val actionsMenuItem = callMethod(toolbarMenu, "findItem", menuActions) as MenuItem
            actionsMenuItem.setOnMenuItemClickListener {
                // Returning false lets Grindr open its own actions menu (with its own Block)
                // when the mod can't send the block now.
                val id = profileId as? String
                if (id == null || !canSendNow()) return@setOnMenuItemClickListener false
                blockUser(id)
                true
            }
        }

        findClass(blockViewModel).hook("R", HookStage.BEFORE) { param ->
            val profileId = param.thisObject().javaClass.declaredFields
                .asSequence()
                .filter { it.type == String::class.java }
                .mapNotNull { field ->
                    try {
                        field.isAccessible = true
                        field.get(param.thisObject()) as? String
                    } catch (e: Exception) { null }
                }
                .firstOrNull { it.isNotEmpty() && it.all { char -> char.isDigit() } }
            // Grindr's own block runs (not cancelled) when the mod can't send its call right now.
            if (profileId == null || !canSendNow()) return@hook
            blockUser(profileId)
            param.setResult(null)
        }
    }

    /** The mod's server line exists and takes calls now (not stopped or backing off). */
    private fun canSendNow(): Boolean =
        GrindrPlus.isServerLineReady && GrindrPlus.serverLine.isAccepting

    private fun blockUser(profileId: String) {
        GrindrPlus.showToast(Toast.LENGTH_SHORT, "Blocking user…")
        GrindrPlus.executeAsync {
            val success = GrindrPlus.httpClient.blockUser(profileId)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User blocked successfully" else "Failed to block user"
            )
        }
    }
}