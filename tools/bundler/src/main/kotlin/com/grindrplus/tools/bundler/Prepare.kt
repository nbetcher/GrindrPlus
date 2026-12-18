package com.grindrplus.tools.bundler

import com.grindrplus.tools.bundler.sources.BundleSource
import com.grindrplus.tools.bundler.sources.FileSource
import com.grindrplus.tools.common.ApkFacts
import com.grindrplus.tools.common.BundleRejected
import com.grindrplus.tools.common.Grindr
import java.io.File
import java.nio.file.Files

/**
 * Makes one download for the server: gets Grindr [versionName] from [source], checks it, and repacks it with the
 * approved name table inside as `name-table.json`. The result is `grindr-<versionCode>-r<tableRevision>.zip` in
 * the out folder, and the index entry that describes it.
 */
object Prepare {

    fun prepare(
        source: BundleSource,
        versionName: String,
        table: File,
        outDir: File,
        officialSha1: String = Grindr.CERT_SHA1,
        abi: String = "arm64-v8a",
    ): IndexEntry {
        // The table is checked first: a table the phone can't use is refused before anything is downloaded.
        val tableBytes = table.readBytes()
        val tableFacts = NameTableCheck.check(tableBytes, table.name)
        if (tableFacts.versionName != versionName) {
            throw BundleRejected("${table.name} is for Grindr ${tableFacts.versionName}, not $versionName")
        }

        val workDir = Files.createTempDirectory("grindr-prepare").toFile()
        try {
            val bundle = try {
                source.fetch(workDir)
            } catch (e: IllegalStateException) {
                // A bundle from a file on disk keeps its own message; a download's names the version and APKPure.
                if (source is FileSource) throw e
                // Most often APKPure no longer offers this version; say so, naming the version.
                val why = e.message.orEmpty().removePrefix("Grindr $versionName could not be downloaded").removePrefix(": ")
                throw IllegalStateException(
                    "Grindr $versionName could not be downloaded from APKPure (it may no longer have this version)" +
                        if (why.isBlank()) "" else ": $why",
                )
            }
            val facts = BundleCheck.verify(bundle, versionName, requiredAbi = abi, officialSha1 = officialSha1)
            if (facts.versionCode != tableFacts.versionCode) {
                throw BundleRejected(
                    "Grindr $versionName is version code ${facts.versionCode}, but ${table.name} is for ${tableFacts.versionCode}",
                )
            }
            val name = Index.zipName(facts.versionCode, tableFacts.revision)
            val out = File(outDir, name)
            Repacker.repack(bundle, facts, out, Repacker.Table(tableBytes, tableFacts.revision))
            return IndexEntry(
                versionName = facts.versionName,
                versionCode = facts.versionCode,
                file = name,
                size = out.length(),
                sha256 = ApkFacts.sha256Hex(out),
                tableRevision = tableFacts.revision,
            )
        } finally {
            workDir.deleteRecursively()
        }
    }
}
