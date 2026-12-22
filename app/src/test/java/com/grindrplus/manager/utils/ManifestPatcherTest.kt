package com.grindrplus.manager.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import pxb.android.axml.Axml
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlWriter
import pxb.android.axml.NodeVisitor

class ManifestPatcherTest {
    private val android = "http://schemas.android.com/apk/res/android"
    private val label = 0x01010001
    private val nameId = 0x01010003
    private val grindr = 0x7f130197
    private val calculator = 0x7f130c92

    private fun manifest(): ByteArray {
        val writer = AxmlWriter()
        writer.ns("android", android, 0)
        val root = writer.child(null, "manifest")
        root.attr(null, "package", -1, NodeVisitor.TYPE_STRING, "com.grindrapp.android")
        root.child(null, "uses-permission").apply {
            attr(android, "name", nameId, NodeVisitor.TYPE_STRING, "android.permission.READ_EXTERNAL_STORAGE")
            end()
        }
        // Something after the permission, where an extra one used to be added.
        val application = root.child(null, "application")
        application.attr(android, "label", label, NodeVisitor.TYPE_REFERENCE, grindr)
        for ((alias, text) in listOf("Original" to grindr, "Discreet" to calculator)) {
            application.child(null, "activity-alias").apply {
                attr(android, "label", label, NodeVisitor.TYPE_REFERENCE, text)
                attr(android, "name", nameId, NodeVisitor.TYPE_STRING, alias)
                end()
            }
        }
        application.end()
        root.end()
        writer.end()
        return writer.toByteArray()
    }

    private fun patched(): Axml.Node {
        val bytes = ManifestPatcher.patchManifest(manifest(), "com.grindrapp.android.one", "Grindr One", false)
        return Axml().also { AxmlReader(bytes).accept(it) }.firsts.single()
    }

    private fun Axml.Node.value(name: String): Any? = attrs.firstOrNull { it.name == name }?.value

    @Test
    fun discreetIconsKeepTheirNames() {
        val application = patched().children.single { it.name == "application" }

        assertEquals("Grindr One", application.value("label"))
        val labels = application.children.associate { it.value("name") to it.value("label") }
        assertEquals(mapOf<Any?, Any?>("Original" to "Grindr One", "Discreet" to calculator), labels)
    }

    @Test
    fun clonesAskForNothingGrindrDoesNot() {
        val root = patched()

        assertEquals("com.grindrapp.android.one", root.value("package"))
        assertEquals(
            listOf<Any?>("android.permission.READ_EXTERNAL_STORAGE"),
            root.children.filter { it.name == "uses-permission" }.map { it.value("name") },
        )
        val application = root.children.single { it.name == "application" }
        assertEquals(listOf("label"), application.attrs.map { it.name })
    }
}
