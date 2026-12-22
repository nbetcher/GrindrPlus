package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.Config
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.presence.OnlineWindow
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import kotlin.time.Duration.Companion.minutes

class OnlineIndicator : Hook(
    NAME,
    "Customize online indicator duration"
) {
    companion object {
        /** The hook's name; also its on/off key in the config (Config.isHookEnabled). */
        const val NAME = "Online indicator"

        /** Grindr's flag that makes the server's "online until" time decide instead of the time last seen. */
        const val ONLINE_UNTIL_FLAG = "online-until-updates"
    }

    // Names are read when the hook starts: the name table may not be installed when the hook is created.
    val utils get() = GrindrNames.name(K.PRESENCE_ONLINE_INDICATOR_UTILS) // search for ' <= 600000;'
    val isFeatureFlagEnabled get() = GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED) // search for 'implements IsFeatureFlagEnabled'

    override fun init() {
        val savedDurationMinutes = Config.get("online_indicator", 3).toString().toInt()
        val savedDurationMillis = savedDurationMinutes.minutes.inWholeMilliseconds

        var known = false
        if (GrindrNames.has(K.PRESENCE_ONLINE_INDICATOR_UTILS)
            && GrindrNames.has(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR)
            && GrindrNames.has(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR_LAST_SEEN)) {
            known = true
            findClass(utils) // shouldShowOnlineIndicator()
                .hook(GrindrNames.name(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR), HookStage.BEFORE) { param ->
                    val lastSeen = param.arg<Long>(GrindrNames.arg(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR_LAST_SEEN))
                    param.setResult(System.currentTimeMillis() - lastSeen <= savedDurationMillis)
                }
        }
        // Several lists (the new grid, albums) ask an "online until" check directly, whatever the flag below says.
        // 26.0.1 has the simple one (only the time), newer Grindr the one that also gets the profile id.
        for (check in listOf(
            UntilCheck(
                K.PRESENCE_ONLINE_UNTIL_SIMPLE,
                K.PRESENCE_ONLINE_UNTIL_SIMPLE_IS_ONLINE,
                K.PRESENCE_ONLINE_UNTIL_SIMPLE_IS_ONLINE_ONLINE_UNTIL,
                null
            ),
            UntilCheck(
                K.PRESENCE_ONLINE_UNTIL_CHECK,
                K.PRESENCE_ONLINE_UNTIL_CHECK_IS_ONLINE,
                K.PRESENCE_ONLINE_UNTIL_CHECK_IS_ONLINE_ONLINE_UNTIL,
                K.PRESENCE_ONLINE_UNTIL_CHECK_IS_ONLINE_PROFILE_ID
            ),
        )) {
            if (listOf(check.classKey, check.methodKey, check.untilKey).all { GrindrNames.has(it) }) {
                known = true
                hookOnlineUntilCheck(check, savedDurationMillis)
            }
        }
        if (!known) {
            logi("Skipping online-indicator duration override: the presence utility was redesigned on this Grindr version")
        }

        if (GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED) && GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED_CHECK)
            && GrindrNames.has(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG) && GrindrNames.has(K.FEATURE_FLAGS_FLAG_GET_KEY)) {
            findClass(isFeatureFlagEnabled)
                .hook(GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED_CHECK), HookStage.BEFORE) { param ->
                    val a = param.args()[GrindrNames.arg(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG)]
                    val flagKey = a!!.javaClass.getMethod(GrindrNames.name(K.FEATURE_FLAGS_FLAG_GET_KEY)).invoke(a)

                    if (flagKey == ONLINE_UNTIL_FLAG)
                        param.setResult(false)
                }
        }

        if (GrindrNames.has(K.PRESENCE_PROFILE_UTILS_V2)
            && GrindrNames.has(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT)
            && GrindrNames.has(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT_ONLINE_UNTIL_THRESHOLD)) {
            findClass(GrindrNames.name(K.PRESENCE_PROFILE_UTILS_V2)) // search for 'R.string.profile_time_online_minutes_ago'
                .hook(GrindrNames.name(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT), HookStage.BEFORE) { param ->
                    val onlineUntilThresholdArg = GrindrNames.arg(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT_ONLINE_UNTIL_THRESHOLD)
                    val onlineUntilThreshold = param.arg<Long>(onlineUntilThresholdArg)
                    if (onlineUntilThreshold == 600000L)
                        param.setArg(onlineUntilThresholdArg, savedDurationMillis)
                }
        }
    }

    // Own profile id as text and as a number, kept together, so the text is turned into a number only when it
    // changes (this check runs for every profile on screen).
    private class OwnId(val text: String, val id: Long?)
    @Volatile private var ownId: OwnId? = null

    private fun ownProfileId(): Long? {
        val text = GrindrPlus.myProfileId
        val known = ownId
        if (known != null && known.text == text) return known.id
        return OwnId(text, text.toLongOrNull()).also { ownId = it }.id
    }

    /** The name-table keys of one "online until" check; [profileIdKey] only where the check gets the profile id. */
    private class UntilCheck(
        val classKey: String,
        val methodKey: String,
        val untilKey: String,
        val profileIdKey: String?
    )

    /**
     * The server sends an "online until" time and one check compares it with the clock. Move that
     * cut-off so someone shows as online for the set number of minutes after they were last active.
     */
    private fun hookOnlineUntilCheck(check: UntilCheck, savedDurationMillis: Long) {
        val untilArg = GrindrNames.arg(check.untilKey)
        val idArg = check.profileIdKey?.takeIf { GrindrNames.has(it) }?.let { GrindrNames.arg(it) }
        if (idArg == null)
            logi("Online indicator: the profile id input was not found, so your own profile also follows the set duration")
        var failed = false
        findClass(GrindrNames.name(check.classKey))
            .hook(GrindrNames.name(check.methodKey), HookStage.BEFORE) { param ->
                try {
                    // Only the yes/no check itself is answered (another method may share its short name).
                    if (!param.returns(Boolean::class.javaPrimitiveType!!)) return@hook
                    // No time, or a number that isn't a clock time: leave Grindr's answer.
                    val onlineUntil = param.args().getOrNull(untilArg) as? Long ?: return@hook
                    if (!OnlineWindow.isBelievable(onlineUntil)) return@hook
                    if (idArg != null) {
                        // Your own profile: leave Grindr's answer.
                        val profileId = param.args().getOrNull(idArg) as? Long
                        if (profileId != null && profileId == ownProfileId()) return@hook
                    }
                    param.setResult(OnlineWindow.isOnline(System.currentTimeMillis(), onlineUntil, savedDurationMillis))
                } catch (e: Throwable) {
                    if (!failed) {
                        failed = true
                        logw("Online indicator: could not check a profile, so Grindr's answer stays (${e.message})")
                    }
                }
            }
    }
}
