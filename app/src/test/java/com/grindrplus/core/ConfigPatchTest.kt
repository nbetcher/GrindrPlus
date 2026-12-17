package com.grindrplus.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigPatchTest {
    private fun patch(vararg ops: JSONObject) = JSONArray().apply { ops.forEach { put(it) } }

    @Test
    fun patch_setCreatesMissingParents() {
        val target = JSONObject()
        ConfigPatch.apply(target, patch(ConfigPatch.set(listOf("clones", "pkg", "x"), 1)))
        assertEquals(1, target.getJSONObject("clones").getJSONObject("pkg").getInt("x"))
    }

    @Test
    fun patch_onlyTouchesItsOwnKeys() {
        val target = JSONObject()
            .put("a", 1)
            .put("clones", JSONObject().put("pkg", JSONObject().put("keep", "yes")))
        ConfigPatch.apply(target, patch(ConfigPatch.set(listOf("clones", "pkg", "x"), 2)))

        assertEquals(1, target.getInt("a"))
        assertEquals("yes", target.getJSONObject("clones").getJSONObject("pkg").getString("keep"))
        assertEquals(2, target.getJSONObject("clones").getJSONObject("pkg").getInt("x"))
    }

    @Test
    fun patch_ifAbsentKeepsAStoredValue() {
        val target = JSONObject().put("x", "stored")
        ConfigPatch.apply(
            target,
            patch(
                ConfigPatch.set(listOf("x"), "default", ifAbsent = true),
                ConfigPatch.set(listOf("y"), "default", ifAbsent = true)
            )
        )
        assertEquals("stored", target.getString("x"))
        assertEquals("default", target.getString("y"))
    }

    @Test
    fun patch_removeAndRootReplace() {
        val target = JSONObject().put("a", 1).put("b", 2)
        ConfigPatch.apply(target, patch(ConfigPatch.remove(listOf("a"))))
        assertFalse(target.has("a"))

        ConfigPatch.apply(target, patch(ConfigPatch.set(emptyList(), JSONObject().put("c", 3))))
        assertFalse(target.has("b"))
        assertEquals(3, target.getInt("c"))
    }

    @Test
    fun patch_valueIsCopiedWhenRecorded() {
        val entry = JSONObject().put("enabled", true)
        val op = ConfigPatch.set(listOf("hooks", "A"), entry)
        entry.put("enabled", false)

        val target = JSONObject()
        ConfigPatch.apply(target, patch(op))
        assertTrue(target.getJSONObject("hooks").getJSONObject("A").getBoolean("enabled"))
    }

    @Test
    fun merge_newestValueWinsForTheSamePath() {
        val merged = ConfigPatch.merge(
            patch(ConfigPatch.set(listOf("x"), 1), ConfigPatch.set(listOf("y"), 1)),
            patch(ConfigPatch.set(listOf("x"), 2))
        )
        assertEquals(2, merged.length())

        val target = JSONObject()
        ConfigPatch.apply(target, merged)
        assertEquals(2, target.getInt("x"))
        assertEquals(1, target.getInt("y"))
    }

    @Test
    fun merge_parentReplacesChildren() {
        val merged = ConfigPatch.merge(
            patch(ConfigPatch.set(listOf("clones", "pkg", "x"), 1)),
            patch(ConfigPatch.set(listOf("clones", "pkg"), JSONObject().put("hooks", JSONObject())))
        )
        assertEquals(1, merged.length())
    }

    @Test
    fun merge_ifAbsentDoesNotHideOlderValue() {
        val merged = ConfigPatch.merge(
            patch(ConfigPatch.set(listOf("x"), "user")),
            patch(ConfigPatch.set(listOf("x"), "default", ifAbsent = true))
        )
        val target = JSONObject()
        ConfigPatch.apply(target, merged)
        assertEquals("user", target.getString("x"))
    }
}
