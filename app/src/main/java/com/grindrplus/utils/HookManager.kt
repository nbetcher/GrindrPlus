package com.grindrplus.utils

import com.grindrplus.core.Config
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.HookGate
import com.grindrplus.hooks.AllowScreenshots
import com.grindrplus.hooks.AntiBlock
import com.grindrplus.hooks.AntiDetection
import com.grindrplus.hooks.AssignmentsInterceptor
import com.grindrplus.hooks.BanManagement
import com.grindrplus.hooks.ChatIndicators
import com.grindrplus.hooks.ChatTerminal
import com.grindrplus.hooks.DisableAnalytics
import com.grindrplus.hooks.DisableBoosting
import com.grindrplus.hooks.DisableShuffle
import com.grindrplus.hooks.DisableUpdates
import com.grindrplus.hooks.DistanceSortedGrid
import com.grindrplus.hooks.EmptyCalls
import com.grindrplus.hooks.EnableUnlimited
import com.grindrplus.hooks.ExpiringMedia
import com.grindrplus.hooks.FeatureGranting
import com.grindrplus.hooks.FlushSession
import com.grindrplus.hooks.LocationSpoofer
import com.grindrplus.hooks.NotificationAlerts
import com.grindrplus.hooks.OnlineIndicator
import com.grindrplus.hooks.ProfileDetails
import com.grindrplus.hooks.ProfileViews
import com.grindrplus.hooks.QuickBlock
import com.grindrplus.hooks.QuickReply
import com.grindrplus.hooks.StatusDialog
import com.grindrplus.hooks.TimberLogging
import com.grindrplus.hooks.UnlimitedAlbums
import com.grindrplus.hooks.UnlimitedProfiles
import com.grindrplus.hooks.UnlockExplorer
import com.grindrplus.hooks.WebSocketAlive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

class HookManager {
    private var hooks = mutableMapOf<KClass<out Hook>, Hook>()

    /** Name to on/off as it was when the hooks started; without those this Grindr version can't run. */
    private val switchedOnAtStart = ConcurrentHashMap<String, Boolean>()

    fun registerHooks(init: Boolean = true) {
        runBlocking(Dispatchers.IO) {
            val hookList = createHooks()

            Config.inOneSave {
                hookList.forEach { hook ->
                    Config.initHookSettings(
                        hook.hookName, hook.hookDesc, hook.defaultOn
                    )
                }
            }

            if (!init) return@runBlocking

            hooks = hookList.associateBy { it::class }.toMutableMap()

            val table = GrindrNames.table

            hooks.values.forEach { hook ->
                // One hook failing to start must not stop the hooks after it.
                try {
                    if (table == null || !HookGate.canRun(table, hook.hookName)) {
                        val missing = table?.missingFor(hook.hookName) ?: listOf("name table")
                        Logger.i("Switched off on this Grindr version: ${hook.hookName} (missing ${missing.joinToString()})")
                    } else {
                        val enabled = Config.isHookEnabled(hook.hookName)
                        switchedOnAtStart[hook.hookName] = enabled
                        if (enabled) {
                            hook.init()
                            Logger.s("Initialized hook: ${hook.hookName}")
                        } else {
                            Logger.i("Hook ${hook.hookName} is disabled.")
                        }
                    }
                } catch (t: Throwable) {
                    Logger.e("Failed to initialize hook ${hook.hookName}: ${t.message ?: t.javaClass.simpleName}")
                    Logger.writeRaw(t.stackTraceToString())
                }
            }
        }
    }

    /**
     * Hooks whose switch differs from when they started. Most can't be started late or stopped in a
     * running Grindr, so only a restart puts these right.
     */
    fun changedSinceStart(): List<String> = changedHooks(switchedOnAtStart, Config::isHookEnabled)

    fun reloadHooks() {
        runBlocking(Dispatchers.IO) {
            hooks.values.forEach { hook -> hook.cleanup() }
            hooks.clear()
            registerHooks()
            Logger.s("Reloaded hooks")
        }
    }

    fun init() {
        registerHooks()
    }

    companion object {
        /** Every hook this build has. */
        fun createHooks(): List<Hook> = listOf(
            AllowScreenshots(),
            AntiBlock(),
            AntiDetection(),
            AssignmentsInterceptor(),
            BanManagement(),
            ChatIndicators(),
            ChatTerminal(),
            DisableAnalytics(),
            DisableBoosting(),
            DisableShuffle(),
            DisableUpdates(),
            DistanceSortedGrid(),
            EmptyCalls(),
            EnableUnlimited(),
            ExpiringMedia(),
            FeatureGranting(),
            FlushSession(),
            LocationSpoofer(),
            NotificationAlerts(),
            OnlineIndicator(),
            ProfileDetails(),
            ProfileViews(),
            QuickBlock(),
            QuickReply(),
            TimberLogging(),
            UnlimitedAlbums(),
            UnlimitedProfiles(),
            UnlockExplorer(),
            StatusDialog(),
            WebSocketAlive()
        )
    }
}

/** Names in [atStart] (name to on/off) for which [isEnabledNow] says something else, sorted. */
internal fun changedHooks(atStart: Map<String, Boolean>, isEnabledNow: (String) -> Boolean): List<String> =
    atStart.filter { (name, enabled) -> isEnabledNow(name) != enabled }.keys.sorted()
