package com.grindrplus

import android.app.Application
import android.util.Log
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.hooks.spoofSignatures
import com.grindrplus.hooks.sslUnpinning
import com.grindrplus.utils.Guard
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedHelpers.findAndHookMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

class XposedLoader : IXposedHookLoadPackage, IXposedHookZygoteInit {
    /** Path of the mod's own APK, used to find the built-in name tables when resources aren't served. */
    private var modulePath: String? = null

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        modulePath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName.startsWith("com.grindrplus")) {
            findAndHookMethod(
                "com.grindrplus.manager.utils.MiscUtilsKt",
                lpparam.classLoader,
                "isLSPosed",
                XC_MethodReplacement.returnConstant(true)
            )
        }

        if (!lpparam.packageName.contains(GRINDR_PACKAGE_NAME)) return

        // Register the hook that starts the mod FIRST, so the early spoofing and unpinning steps can never
        // stop it from running. Those steps run before the mod attaches, so the mod's own logger isn't up
        // yet; a wrapped step that throws (for example a class named as a hook argument that is gone on a
        // newer Grindr) is logged through the Xposed log and skipped, and start-up carries on.
        Application::class.java.hook("attach", HookStage.AFTER) {
            val application = it.thisObject()
            GrindrPlus.init(application, modulePath?.let { path -> File(path) })
        }

        val earlyLog: (String) -> Unit = { message -> Log.i("GrindrPlus", message) }
        Guard.step("signature spoofing", earlyLog) { spoofSignatures(lpparam) }
        if (BuildConfig.DEBUG) {
            Guard.step("SSL unpinning", earlyLog) { sslUnpinning(lpparam) }
        }
    }
}