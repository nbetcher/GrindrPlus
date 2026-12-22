package com.grindrplus.utils

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.ui.Utils

abstract class Hook(
    val hookName: String,
    val hookDesc: String = "",
    /** The toggle's default when the hook has no saved setting yet. Off for opt-in, battery-costly hooks. */
    val defaultOn: Boolean = true,
) {
    /**
     * Hook specific initialization.
     */
    open fun init() {}

    /**
     * Hook specific cleanup.
     */
    open fun cleanup() {}

    protected fun isHookEnabled(): Boolean {
        return Config.isHookEnabled(hookName)
    }

    protected fun findClass(name: String): Class<*> {
        return GrindrPlus.loadClass(name)
    }

    protected fun getResource(name: String, type: String): Int {
        return Utils.getId(name, type, GrindrPlus.context)
    }
}