package com.grindrplus.hooks

import com.grindrplus.core.Config
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import kotlin.time.Duration.Companion.minutes

class OnlineIndicator : Hook(
    "Online indicator",
    "Customize online indicator duration"
) {
    // Names are read when the hook starts: the name table may not be installed when the hook is created.
    val utils get() = GrindrNames.name(K.PRESENCE_ONLINE_INDICATOR_UTILS) // search for ' <= 600000;'
    val isFeatureFlagEnabled get() = GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED) // search for 'implements IsFeatureFlagEnabled'

    override fun init() {
        val savedDurationMinutes = Config.get("online_indicator", 3).toString().toInt()
        val savedDurationMillis = savedDurationMinutes.minutes.inWholeMilliseconds

        findClass(utils)// shouldShowOnlineIndicator()
            .hook(GrindrNames.name(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR), HookStage.BEFORE) { param ->
                val lastSeen = param.arg<Long>(GrindrNames.arg(K.PRESENCE_ONLINE_INDICATOR_UTILS_SHOULD_SHOW_ONLINE_INDICATOR_LAST_SEEN))
                param.setResult(System.currentTimeMillis() - lastSeen <= savedDurationMillis)
            }

        findClass(isFeatureFlagEnabled)
            .hook(GrindrNames.name(K.FEATURE_FLAGS_IS_ENABLED_CHECK), HookStage.BEFORE) { param ->
                val a = param.args()[GrindrNames.arg(K.FEATURE_FLAGS_IS_ENABLED_CHECK_FLAG)]
                val flagKey = a!!.javaClass.getMethod(GrindrNames.name(K.FEATURE_FLAGS_FLAG_GET_KEY)).invoke(a)

                if (flagKey == "online-until-updates")
                    param.setResult(false)
            }

        findClass(GrindrNames.name(K.PRESENCE_PROFILE_UTILS_V2)) // search for 'R.string.profile_time_online_minutes_ago'
            .hook(GrindrNames.name(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT), HookStage.BEFORE) { param ->
                val onlineUntilThresholdArg = GrindrNames.arg(K.PRESENCE_PROFILE_UTILS_V2_ONLINE_TEXT_ONLINE_UNTIL_THRESHOLD)
                val onlineUntilThreshold = param.arg<Long>(onlineUntilThresholdArg)
                if (onlineUntilThreshold == 600000L)
                    param.setArg(onlineUntilThresholdArg, savedDurationMillis)
            }

    }
}