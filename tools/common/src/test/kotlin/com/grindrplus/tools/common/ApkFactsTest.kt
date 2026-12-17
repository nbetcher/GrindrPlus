package com.grindrplus.tools.common

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkFactsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun readsManifestAndSigner() {
        val apk = TestApks.build(tmp.root, "split.apk", versionCode = 7, split = "config.xhdpi", key = TestKey.B)
        val facts = ApkFacts.of(apk)
        assertEquals(7L, facts.versionCode)
        assertEquals("config.xhdpi", facts.split)
        assertEquals(Grindr.PACKAGE, facts.packageName)
        assertEquals(setOf(TestApks.sha1(TestKey.B)), facts.certSha1s)
    }
}
