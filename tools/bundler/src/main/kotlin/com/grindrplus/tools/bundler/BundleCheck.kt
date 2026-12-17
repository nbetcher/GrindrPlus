package com.grindrplus.tools.bundler

import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleFile
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.Grindr
import java.io.File

/** The version a checked bundle holds. */
data class BundleFacts(val versionName: String, val versionCode: Long)

/** Refuses anything that is not a complete, single-version Grindr bundle signed by Grindr. */
object BundleCheck {

    fun verify(
        bundle: BundleFile,
        expectVersionName: String?,
        expectVersionCode: Long? = null,
        requiredAbi: String = "arm64-v8a",
        officialSha1: String = Grindr.CERT_SHA1,
    ): BundleFacts {
        if (bundle.apks.isEmpty()) throw BundleRejected("This bundle has no main APK")
        val facts = bundle.apks.sortedBy { it.name }.map { it to readFacts(it) }

        // Every file must be Grindr's and signed by Grindr alone.
        val official = setOf(officialSha1.lowercase())
        for ((apk, f) in facts) {
            if (f.certSha1s.map { it.lowercase() }.toSet() != official) {
                throw BundleRejected("Not signed by Grindr: ${apk.name}")
            }
            if (f.packageName != Grindr.PACKAGE) {
                throw BundleRejected("Not Grindr: ${apk.name} is ${f.packageName}")
            }
        }

        val mains = facts.filter { it.second.split == null }
        val base = when (mains.size) {
            1 -> mains.single().second
            0 -> throw BundleRejected("This bundle has no main APK")
            else -> throw BundleRejected("This bundle has more than one main APK")
        }

        // All parts must come from the same release. Splits may leave the version name out.
        for ((_, f) in facts) {
            val sameCode = f.versionCode == base.versionCode
            val sameName = f.versionName.isEmpty() || f.versionName == base.versionName
            if (!sameCode || !sameName) throw BundleRejected("The files are from different Grindr versions")
        }

        val splits = facts.mapNotNull { it.second.split }
        val repeated = splits.groupBy { it }.filterValues { it.size > 1 }.keys.sorted()
        if (repeated.isNotEmpty()) throw BundleRejected("This bundle has the same part twice: ${repeated.first()}")

        if (expectVersionName != null && expectVersionName != base.versionName) {
            throw BundleRejected("Asked for $expectVersionName but got ${base.versionName}")
        }
        if (expectVersionCode != null && expectVersionCode != base.versionCode) {
            throw BundleRejected("Asked for $expectVersionCode but got ${base.versionCode}")
        }

        val abiSplit = abiSplitName(requiredAbi)
        if (abiSplit !in splits) throw BundleRejected("Missing the part for $requiredAbi phones")

        return BundleFacts(base.versionName, base.versionCode)
    }

    /** An APK that can't be read (broken archive or manifest) is refused as damaged. */
    private fun readFacts(apk: File): ApkFacts = try {
        ApkFacts.of(apk)
    } catch (e: BundleRejected) {
        throw e
    } catch (e: Exception) {
        throw BundleRejected("${apk.name} is damaged")
    }

    /** The manifest split name of a processor part: arm64-v8a -> config.arm64_v8a. */
    fun abiSplitName(abi: String): String = "config." + abi.replace('-', '_')
}
