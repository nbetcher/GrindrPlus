package com.grindrplus.hooks

import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.commands.LeftoverResets
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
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
    // Names are read when the hook starts: the name table may not be installed when the hook is created.
    private val blockViewModel get() = GrindrNames.name(K.BLOCK_BLOCK_VIEW_MODEL) // search for '("STATUS_BLOCK_DIALOG_SHOWN", 1)'
    private val profileViewHolder get() = GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER) // search for 'com.grindrapp.android.ui.profileV2.ProfileViewHolder$onBind$3'

    override fun init() {
        findClass(profileViewHolder).hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_BIND), HookStage.AFTER) { param ->
            val arg0 = param.arg(GrindrNames.arg(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_BIND_HOLDER)) as Any
            val profileId = param.args().getOrNull(GrindrNames.arg(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_BIND_PROFILE_ID)) ?: return@hook
            val viewBinding = getObjectField(arg0, GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDING))
            val profileToolbar = getObjectField(viewBinding, GrindrNames.name(K.PROFILE_PROFILE_VIEW_BINDING_TOOLBAR))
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

        findClass(blockViewModel).hook(GrindrNames.name(K.BLOCK_BLOCK_VIEW_MODEL_BLOCK), HookStage.BEFORE) { param ->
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

    /**
     * The mod's server line would send the block at once. If it had to wait, closing Grindr would lose it,
     * and Grindr's own block was already cancelled by then.
     */
    private fun canSendNow(): Boolean =
        GrindrPlus.isServerLineReady && GrindrPlus.serverLine.canSendAtOnce

    private fun blockUser(profileId: String) {
        GrindrPlus.showToast(Toast.LENGTH_SHORT, "Blocking user…")
        GrindrPlus.executeAsync {
            LeftoverResets.forget(GrindrPlus.myProfileId, profileId)
            val success = GrindrPlus.httpClient.blockUser(profileId)
            GrindrPlus.showToast(
                Toast.LENGTH_LONG,
                if (success) "User blocked successfully" else "Failed to block user"
            )
        }
    }
}