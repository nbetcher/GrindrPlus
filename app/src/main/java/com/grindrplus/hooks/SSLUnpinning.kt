package com.grindrplus.hooks

import android.annotation.SuppressLint
import com.grindrplus.utils.Guard
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers.callMethod
import de.robv.android.xposed.XposedHelpers.setObjectField
import de.robv.android.xposed.XposedHelpers.findAndHookConstructor
import de.robv.android.xposed.XposedHelpers.findAndHookMethod
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

@OptIn(ExperimentalStdlibApi::class)
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager", "BadHostnameVerifier")
fun sslUnpinning(param: XC_LoadPackage.LoadPackageParam) {
    // Runs before the mod attaches, so the mod's own logger isn't up yet: log through the Xposed log.
    // Each hook is on its own: if a class is gone on this Grindr version (okhttp was rebuilt on 26.28.0,
    // so the two okhttp hooks find nothing there), that step is skipped and the rest still run. Only the
    // system trust-manager step works on 26.28.0; that is enough and nothing stops start-up.
    val log: (String) -> Unit = { XposedBridge.log("GrindrPlus: $it") }

    Guard.step("SSL unpinning: trust all certificates on the app's network client", log) {
        findAndHookConstructor(
            "okhttp3.OkHttpClient\$Builder",
            param.classLoader,
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam<*>) {
                    callMethod(
                        param.thisObject,
                        "sslSocketFactory",
                        unsafeSslContext.socketFactory,
                        unsafeTrustManager
                    )
                    // the builder does not have hostnameVerifier() method
                    setObjectField(
                        param.thisObject,
                        "hostnameVerifier",
                        object : HostnameVerifier {
                            override fun verify(hostname: String?, session: SSLSession?): Boolean = true
                        }
                    )
                }
            }
        )
    }

    Guard.step("SSL unpinning: turn off certificate pinning", log) {
        findAndHookMethod(
            "okhttp3.OkHttpClient\$Builder",
            param.classLoader,
            "certificatePinner",
            "okhttp3.CertificatePinner",
            XC_MethodReplacement.DO_NOTHING
        )
    }

    Guard.step("SSL unpinning: accept the system certificate check", log) {
        findAndHookMethod(
            "com.android.org.conscrypt.TrustManagerImpl",
            param.classLoader,
            "verifyChain",
            List::class.java, // List<X509Certificate> untrustedChain
            List::class.java, // List<TrustAnchor> trustAnchorChain
            String::class.java, // String host
            Boolean::class.java, // boolean clientAuth
            ByteArray::class.java, // byte[] ocspData
            ByteArray::class.java, // byte[] tlsSctData
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam<*>) {
                    param.result = param.args[0]
                }
            }
        )
    }
}

val unsafeTrustManager = @SuppressLint("CustomX509TrustManager")
object : X509TrustManager {
    @SuppressLint("TrustAllX509TrustManager")
    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
    }

    @SuppressLint("TrustAllX509TrustManager")
    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

// "TLS" and not "TLSv1.3": Android 8 and 9 don't know that name.
val unsafeSslContext: SSLContext = SSLContext.getInstance("TLS").apply {
    val trustAlLCerts = arrayOf<TrustManager>(unsafeTrustManager)
    this.init(null, trustAlLCerts, SecureRandom())
}