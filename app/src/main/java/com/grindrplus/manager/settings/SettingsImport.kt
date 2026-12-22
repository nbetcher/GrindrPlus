package com.grindrplus.manager.settings

import org.json.JSONException
import org.json.JSONObject

/** What [checkImportedSettings] says about a picked file. */
sealed interface ImportCheck {
    /** Our own settings, ready to be stored. */
    class Ok(val settings: JSONObject) : ImportCheck

    /** Not usable; [message] tells the user why. */
    class Refused(val message: String) : ImportCheck
}

/**
 * Checks that [text] is a GrindrPlus settings file, so another app's file can't wipe everything.
 * Every export has `clones` with a `hooks` object per app; files from older versions have
 * `hooks` at the top instead.
 */
fun checkImportedSettings(text: String): ImportCheck {
    val settings = try {
        JSONObject(text)
    } catch (_: JSONException) {
        // The exception's text isn't logged: it can hold the whole file.
        return ImportCheck.Refused("Not imported: this file is empty or damaged")
    }

    val isOurs = if (settings.has("clones")) {
        settings.packageSettings().any { it.optJSONObject("hooks") != null }
    } else {
        settings.optJSONObject("hooks") != null
    }
    if (!isOurs) return ImportCheck.Refused("Not imported: this isn't a GrindrPlus settings file")

    dropResetOrders(settings)
    return ImportCheck.Ok(settings)
}

/** "Reset on next start" was meant for back then: an old file must not delete anything now. */
private fun dropResetOrders(settings: JSONObject) {
    (settings.packageSettings() + settings).forEach {
        it.remove("reset_database")
        it.remove("reset_database_request")
    }
}

private fun JSONObject.packageSettings(): List<JSONObject> {
    val clones = optJSONObject("clones") ?: return emptyList()
    return clones.keys().asSequence().toList().mapNotNull { clones.optJSONObject(it) }
}
