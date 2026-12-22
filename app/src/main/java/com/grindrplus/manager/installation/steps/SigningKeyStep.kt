package com.grindrplus.manager.installation.steps

import android.content.Context
import com.grindrplus.bridge.CallerGate
import com.grindrplus.manager.installation.BaseStep
import com.grindrplus.manager.installation.Print
import com.grindrplus.manager.utils.KeyStoreUtils

/**
 * Opens the signing key, or makes one on the first install, before anything is downloaded: a key problem
 * then shows up at once and not after minutes of work. Also says so when [targetPackage] on this phone was
 * signed with another key. That is only a warning: on phones with signature checks off the update still works.
 */
class SigningKeyStep(
    private val keyStoreUtils: KeyStoreUtils,
    private val targetPackage: String,
) : BaseStep() {
    override val name = "Checking the signing key"

    override suspend fun doExecute(context: Context, print: Print) {
        if (keyStoreUtils.openOrCreateKey()) {
            print(
                "WARNING: The signing key on this phone was damaged, so a new one was made. " +
                    "A Grindr patched before can't be updated with it."
            )
        }
        // Empty or null: not installed, or its certificate can't be read.
        val installed = CallerGate.certSha1s(context.packageManager, targetPackage).orEmpty()
        val own = keyStoreUtils.certificateSha1()
        if (installed.isNotEmpty() && own != null && own !in installed) {
            print(
                "WARNING: Grindr on this phone was signed with a different key, " +
                    "so this install probably can't update it"
            )
        }
    }
}
