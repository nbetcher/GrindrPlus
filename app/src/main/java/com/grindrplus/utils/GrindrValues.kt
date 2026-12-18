package com.grindrplus.utils

import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.MissingGrindrName
import de.robv.android.xposed.XposedHelpers

/**
 * Reads and writes a Grindr value that older versions reach through a getter or setter and newer versions keep
 * only in a field (the catalog's "either" groups). The getter or setter is always tried first, so on versions
 * that still have it nothing changes.
 *
 * Only for code that reads or writes the value. A hook that changes what a getter returns can't move to a field
 * this way.
 */
object GrindrValues {
    /** Reads a value through its getter, or straight from its field where Grindr removed the getter. */
    fun read(obj: Any, getterKey: String, fieldKey: String): Any? = when {
        GrindrNames.has(getterKey) -> XposedHelpers.callMethod(obj, GrindrNames.name(getterKey))
        GrindrNames.has(fieldKey) -> XposedHelpers.getObjectField(obj, GrindrNames.name(fieldKey))
        else -> throw MissingGrindrName(getterKey)
    }

    /**
     * Sets a value through its setter, or straight into its field where Grindr removed the setter. A field of a
     * primitive type (such as `long`) takes the boxed value.
     */
    fun write(obj: Any, setterKey: String, fieldKey: String, value: Any?) {
        when {
            GrindrNames.has(setterKey) -> XposedHelpers.callMethod(obj, GrindrNames.name(setterKey), value)
            GrindrNames.has(fieldKey) -> XposedHelpers.setObjectField(obj, GrindrNames.name(fieldKey), value)
            else -> throw MissingGrindrName(setterKey)
        }
    }
}
