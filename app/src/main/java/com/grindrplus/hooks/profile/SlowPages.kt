package com.grindrplus.hooks.profile

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.Throttle
import com.grindrplus.utils.hook
import com.grindrplus.utils.hookConstructor
import de.robv.android.xposed.XposedHelpers.getIntField
import de.robv.android.xposed.XposedHelpers.getObjectField
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Notices a profile page that stays black: bound to a profile, but still without its content after a while. Writes
 * one log line (how long, and what Grindr's content builder waits for) and tells the user. Changes nothing.
 */
internal object SlowPages {
    private const val NAME = "Profile pages"
    private const val TOAST_EVERY_MS = 60_000L
    private const val MAX_BUILDERS = 16

    private class Watch(val profileId: String, val since: Long) {
        var looks = 0
    }

    /** What each page is bound to, while it has no content. Main thread only, like the binding itself. */
    private val watches = WeakHashMap<Any, Watch>()

    /** The latest content builder per profile id. */
    private val builders = object : LinkedHashMap<String, WeakReference<Any>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WeakReference<Any>>?): Boolean =
            size > MAX_BUILDERS
    }

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val toasts = Throttle(TOAST_EVERY_MS) { SystemClock.elapsedRealtime() }
    private val errorLogged = AtomicBoolean(false)

    fun start() {
        val needed = listOf(
            K.PROFILE_PROFILE_VIEW_HOLDER_BINDER,
            K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_BIND_PAGE,
            K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_FILLED_PROFILE_ID,
            K.PROFILE_PAGE_ITEM,
            K.PROFILE_PAGE_ITEM_PROFILE_ID,
        )
        if (!needed.all { GrindrNames.has(it) }) {
            Logger.i("Not watching for black profile pages: names missing on this Grindr version", LogSource.HOOK, NAME)
            return
        }
        val itemType = GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_PAGE_ITEM))
        GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER))
            .hook(GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_BIND_PAGE), HookStage.AFTER) { param ->
                quietly {
                    val item = param.args().singleOrNull()
                    val page = param.nullableThisObject()
                    if (page != null && itemType.isInstance(item)) onBound(page, profileIdOf(item))
                }
            }
        quietly { watchBuilders(itemType) }
    }

    /** Remembers each content builder by the profile it works for, to ask it later where it waits. */
    private fun watchBuilders(itemType: Class<*>) {
        if (!GrindrNames.has(K.PROFILE_CONTENT_BUILDER) || !GrindrNames.has(K.PROFILE_CONTENT_BUILDER_STEP)) return
        GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_CONTENT_BUILDER)).hookConstructor(HookStage.AFTER) { param ->
            quietly {
                val builder = param.nullableThisObject()
                // The caller's continuation holds the page's item.
                val item = param.args().lastOrNull()?.let { caller ->
                    caller.javaClass.declaredFields.filter { it.type == itemType }
                        .firstNotNullOfOrNull { it.isAccessible = true; it.get(caller) }
                }
                if (builder != null && item != null) {
                    val id = profileIdOf(item)
                    synchronized(builders) {
                        builders.remove(id)
                        builders[id] = WeakReference(builder)
                    }
                }
            }
        }
    }

    private fun onBound(page: Any, profileId: String) {
        if (filledId(page) == profileId) {
            watches.remove(page)
            return
        }
        // Grindr binds a page again and again while it waits: the wait counts from the first time.
        if (watches[page]?.profileId == profileId) return
        val watch = Watch(profileId, SystemClock.elapsedRealtime())
        watches[page] = watch
        lookLater(WeakReference(page), watch)
    }

    private fun lookLater(pageRef: WeakReference<Any>, watch: Watch) {
        handler.postDelayed({ quietly { look(pageRef, watch) } }, PAGE_WAIT_MS)
    }

    private fun look(pageRef: WeakReference<Any>, watch: Watch) {
        val page = pageRef.get() ?: return
        watch.looks++
        val stillBound = watches[page] === watch
        val attached = (getObjectField(page, "itemView") as? View)?.isAttachedToWindow == true
        when (checkPage(stillBound, watch.profileId, filledId(page), attached, watch.looks)) {
            PageCheck.FORGET -> if (stillBound) watches.remove(page)
            PageCheck.LOOK_AGAIN -> lookLater(pageRef, watch)
            // The watch stays, so the same wait isn't reported twice.
            PageCheck.REPORT -> report(watch)
        }
    }

    private fun report(watch: Watch) {
        val seconds = (SystemClock.elapsedRealtime() - watch.since) / 1000
        val builder = synchronized(builders) { builders[watch.profileId]?.get() }
        val step = builder?.let { getIntField(it, GrindrNames.name(K.PROFILE_CONTENT_BUILDER_STEP)) }
        Logger.w("A profile page is still empty after $seconds s. Grindr waits at step: ${pageStepName(step)}", LogSource.HOOK, NAME)
        if (toasts.allow()) {
            GrindrPlus.showToast(Toast.LENGTH_SHORT, "Grindr's server is slow to answer. This profile isn't loaded yet.")
        }
    }

    private fun profileIdOf(item: Any?): String =
        getObjectField(item, GrindrNames.name(K.PROFILE_PAGE_ITEM_PROFILE_ID)) as String

    private fun filledId(page: Any): String? =
        getObjectField(page, GrindrNames.name(K.PROFILE_PROFILE_VIEW_HOLDER_BINDER_FILLED_PROFILE_ID)) as? String

    /** Nothing here may disturb Grindr's page. */
    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (errorLogged.compareAndSet(false, true)) {
                Logger.w("Watching profile pages: ${t.javaClass.simpleName}: ${t.message}", LogSource.HOOK, NAME)
            }
        }
    }
}
