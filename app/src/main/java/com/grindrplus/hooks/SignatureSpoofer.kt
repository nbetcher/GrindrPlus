package com.grindrplus.hooks

import android.content.Context
import android.content.ContextWrapper
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.utils.Guard
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XposedHelpers.findAndHookMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

private const val packageSignature = "823f5a17c33b16b4775480b31607e7df35d67af8"
private const val firebaseInstallationServiceClient =
    "com.google.firebase.installations.remote.FirebaseInstallationServiceClient"
private const val configRealtimeHttpClient =
    "com.google.firebase.remoteconfig.internal.ConfigRealtimeHttpClient"
private const val configFetchHttpClient =
    "com.google.firebase.remoteconfig.internal.ConfigFetchHttpClient"

@OptIn(ExperimentalStdlibApi::class)
fun spoofSignatures(param: XC_LoadPackage.LoadPackageParam) {
    // This runs before the mod attaches, so the mod's own logger isn't up yet; log through the Xposed log.
    // Each hook is wrapped on its own: a class or method that a newer Grindr no longer ships by that name is
    // logged and skipped, and the remaining hooks still run. The skipped parts are a phone check for Nick.
    val log = { message: String -> XposedBridge.log("GrindrPlus: $message") }

    listOf(
        firebaseInstallationServiceClient,
        configRealtimeHttpClient,
        configFetchHttpClient
    ).forEach { className ->
        Guard.step("$className#getFingerprintHashForPackage", log) {
            findAndHookMethod(
                className,
                param.classLoader,
                "getFingerprintHashForPackage",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam<*>) {
                        param.result = packageSignature
                    }
                })
        }
    }

    Guard.step("ly.img.android.c#d", log) {
        findAndHookMethod(
            "ly.img.android.c",
            param.classLoader,
            "d", // getPackageName
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam<*>) {
                    param.result = GRINDR_PACKAGE_NAME
                }
            })
    }

    // The Facebook SDK tries to handle the login using the Facebook app in case it is installed.
    // However, the Facebook app does signature checks with the app that is requesting the authentication,
    // which ends up making the Facebook server reject with an invalid key hash for the app signature.
    // Override the Facebook SDK to always handle the login using the web browser, which does not perform
    // signature checks.
    //
    // Always return 0 (no Intent was launched) instead of trying to authorize with the Facebook app, to
    // make the login fallback to a web browser window. The original must not run: it already opens the app.
    //
    Guard.step("com.facebook.login.KatanaProxyLoginMethodHandler#tryAuthorize", log) {
        findAndHookMethod(
            "com.facebook.login.KatanaProxyLoginMethodHandler",
            param.classLoader,
            "tryAuthorize",
            XposedHelpers.findClass("com.facebook.login.LoginClient\$Request", param.classLoader),
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam<*>) {
                    param.result = 0
                }
            }
        )
    }

    if (param.packageName != GRINDR_PACKAGE_NAME) {
        val clonePackage = param.packageName

        // Grindr's ban appeal asks for its file provider by a fixed name, but a clone's provider is named after the
        // clone. Only the whole fixed name is replaced: a clone's own provider name starts the same way.
        Guard.step("androidx.core.content.FileProvider#getUriForFile", log) {
            findAndHookMethod(
                "androidx.core.content.FileProvider",
                param.classLoader,
                "getUriForFile",
                Context::class.java,
                String::class.java, // authority
                File::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam<*>) {
                        if (param.args[1] == "$GRINDR_PACKAGE_NAME.fileprovider") {
                            param.args[1] = "$clonePackage.fileprovider"
                        }
                    }
                }
            )
        }

        fun isFirebaseInstallationServiceClient() = Thread.currentThread().stackTrace.any {
            it.className.startsWith("com.google.firebase.installations.remote.FirebaseInstallationServiceClient")
        }

        Guard.step("ContextWrapper#getPackageName", log) {
            findAndHookMethod(
                ContextWrapper::class.java,
                "getPackageName",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam<*>) {
                        if (isFirebaseInstallationServiceClient()) {
                            param.result = GRINDR_PACKAGE_NAME
                        }
                    }
                }
            )
        }

        Guard.step("com.google.firebase.messaging.Metadata#getPackageInfo", log) {
            findAndHookMethod(
                "com.google.firebase.messaging.Metadata",
                param.classLoader,
                "getPackageInfo",
                String::class.java,  // packageName
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam<*>) {
                        if ((param.args[0] as String).contains("grindr")) {
                            param.args[0] = GRINDR_PACKAGE_NAME
                        }
                    }
                }
            )
        }
    }
}