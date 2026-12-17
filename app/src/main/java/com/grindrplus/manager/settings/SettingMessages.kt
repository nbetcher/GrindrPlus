package com.grindrplus.manager.settings

import com.grindrplus.core.SettingsSource
import com.grindrplus.manager.SpoofFetchOutcome

/**
 * What to tell the user after a setting changed. Only live settings are saved straight away;
 * otherwise the change is not saved (it is kept and sent only if the settings load later).
 */
fun settingChangedMessage(source: SettingsSource): String =
    if (source == SettingsSource.LIVE) {
        "Setting updated"
    } else {
        "Not saved: settings couldn't be loaded. Try again later."
    }

/** What to tell the user after "Fetch latest spoofed version", from what the fetch reported. */
fun spoofFetchMessage(outcome: SpoofFetchOutcome, live: Boolean, nameAfter: String): String = when {
    !live || outcome == SpoofFetchOutcome.NOT_LOADED -> "Not fetched: settings couldn't be loaded"
    outcome == SpoofFetchOutcome.UPDATED -> "Spoofed version updated to $nameAfter"
    outcome == SpoofFetchOutcome.UNCHANGED -> "Spoofed version is already the latest"
    else -> "Couldn't fetch the latest version. Check your connection."
}
