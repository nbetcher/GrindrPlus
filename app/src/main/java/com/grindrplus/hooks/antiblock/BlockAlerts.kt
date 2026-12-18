package com.grindrplus.hooks.antiblock

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.bridge.BridgeService
import com.grindrplus.core.Config
import com.grindrplus.core.DatabaseHelper
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.connections.CallPriority
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.connections.OutboxMessage
import com.grindrplus.core.http.Client
import com.grindrplus.core.http.ProfileLookup
import com.grindrplus.hooks.AntiBlock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells the user when someone blocks (or unblocks) them. Two paths:
 * - Live: Grindr's `chat.v1.conversation.delete` event while the app is open.
 * - Background: on app resume (at most every 2 minutes, plus once shortly after start),
 *   the saved list of chat partners is compared with the current one. Partners who
 *   vanished get a background profile lookup; only a profile that is no longer
 *   visible produces an alert. This path never sends "unblocked".
 * The user's own deletes, blocks and unblocks (see [OwnActions]) never alert.
 */
object BlockAlerts {
    private const val DELETE_EVENT = "chat.v1.conversation.delete"
    private const val FIRST_CHECK_DELAY_MS = 20_000L
    private const val CHECK_INTERVAL_MS = 120_000L
    private const val MAX_LOOKUPS_PER_CHECK = 10
    private const val SNAPSHOT_FILE = "grindrplus_chat_partners.json"
    /** How long a partner the user removed is kept out of the saved list in memory. */
    private const val REMOVED_MEMORY_MS = 10 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val checkRunning = AtomicBoolean(false)
    private val storeLock = Mutex()
    private lateinit var store: SnapshotStore
    private val recentlyRemoved = RecentlyRemoved(REMOVED_MEMORY_MS) { SystemClock.elapsedRealtime() }

    /** Earliest time (elapsed realtime) an app resume may start a background check. Opens after the first check. */
    @Volatile
    private var nextResumeCheckAt = Long.MAX_VALUE

    /** Call once from init, after hooks. Does nothing when the Anti Block hook is off. */
    fun start() {
        if (!isEnabled()) {
            logd("Anti Block is off, block alerts not started")
            return
        }
        if (Config.get("force_old_anti_block_behavior", false) as Boolean) {
            logd("Old Anti Block behavior forced, block alerts not started")
            return
        }
        if (!started.compareAndSet(false, true)) return

        try {
            store = SnapshotStore(File(GrindrPlus.context.filesDir, SNAPSHOT_FILE))
            OwnActions.onPartnersRemoved = ::forgetPartners
            scope.launch { collectLiveEvents() }
            registerResumeTrigger()
            scope.launch {
                HumanDelay.pause("blockAlerts.firstCheck", FIRST_CHECK_DELAY_MS)
                val ran = runBackgroundCheck()
                nextResumeCheckAt = SystemClock.elapsedRealtime() + if (ran) CHECK_INTERVAL_MS else 0L
            }
            logd("Block alerts started")
        } catch (e: Exception) {
            loge("Failed to start block alerts: ${e.message}")
            Logger.writeRaw(e.stackTraceToString())
        }
    }

    // ---- Live path ----

    private suspend fun collectLiveEvents() {
        GrindrPlus.serverNotifications.collect { notification ->
            if (notification.typeValue != DELETE_EVENT) return@collect
            val payload = notification.payload ?: return@collect
            try {
                handleLiveEvent(payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loge("Error handling block/unblock event: ${e.message ?: "Unknown error"}")
                Logger.writeRaw(e.stackTraceToString())
            }
        }
    }

    private suspend fun handleLiveEvent(payload: JSONObject) {
        if (!isEnabled()) return
        val array = payload.optJSONArray("conversationIds") ?: return
        val conversationIds = (0 until array.length())
            .mapNotNull { index -> array.optString(index).takeIf { it.isNotEmpty() } }

        val myId = myIdOrNull() ?: run {
            logd("Own profile id not known yet, skipping delete event")
            return
        }

        val (conversationId, partner) = conversationIds.firstNotNullOfOrNull { id ->
            ConversationSnapshot.partnerOf(id, myId)?.let { id to it }
        } ?: run {
            logd("Skipping delete event without a one-to-one chat partner")
            return
        }

        if (OwnActions.explains(partner, conversationId)) {
            logd("Chat with $partner was removed by the user, no alert")
            return
        }
        if (isBlockedByMe(partner)) return

        val client = clientOrNull() ?: run {
            logd("Server client not ready yet, checking $partner at the next background check")
            rememberForRetry(partner, myId)
            return
        }

        val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)
        if (lookup is ProfileLookup.Unknown) {
            // Never drop the event: the chat stays (Anti Block), so only a retry can catch it.
            logd("No answer for $partner, checking again at the next background check")
            rememberForRetry(partner, myId)
            return
        }
        when (decide(lookup, fromLiveEvent = true, alreadyAlerted = isAlerted(partner))) {
            BlockDecision.ALERT_BLOCKED ->
                alertBlocked(partner, chatName(conversationId) ?: savedName(partner))
            BlockDecision.ALERT_UNBLOCKED ->
                alertUnblocked(partner, (lookup as? ProfileLookup.Visible)?.displayName)
            BlockDecision.NOTHING -> {}
        }
    }

    // ---- Background path ----

    private fun registerResumeTrigger() {
        val application = GrindrPlus.context as? Application
            ?: GrindrPlus.context.applicationContext as? Application
            ?: run {
                logw("No application context, background block check runs only at start")
                return
            }

        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = onAppResumed()
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** Runs on the main thread: only a time check here, the work goes to IO. */
    private fun onAppResumed() {
        val now = SystemClock.elapsedRealtime()
        if (now < nextResumeCheckAt || checkRunning.get()) return
        nextResumeCheckAt = now + CHECK_INTERVAL_MS
        scope.launch {
            // Not ready yet (no own id, no client, database not readable): let the next resume try again.
            if (!runBackgroundCheck()) nextResumeCheckAt = SystemClock.elapsedRealtime()
        }
    }

    /** Returns false when the check couldn't run (not ready yet, or already running). */
    private suspend fun runBackgroundCheck(): Boolean {
        if (!isEnabled()) return false
        if (!checkRunning.compareAndSet(false, true)) return false
        try {
            val myId = myIdOrNull() ?: return false
            val client = clientOrNull() ?: return false
            val chats = readChats() ?: return false

            val current = ConversationSnapshot.partners(chats.keys.toList(), myId)
            if (current.isEmpty()) {
                logd("No one-to-one chats found, nothing to compare")
                return true
            }
            val currentNames = HashMap<Long, String>()
            chats.forEach { (conversationId, name) ->
                val partner = ConversationSnapshot.partnerOf(conversationId, myId) ?: return@forEach
                if (name != null) currentNames[partner] = name
            }

            val saved = storeLock.withLock { store.read() }
            // Only this account's saved state counts (U18): another account's partners, or a
            // file from before the owner was stored, start fresh instead of being compared.
            val previous = ConversationSnapshot.forOwner(saved, myId)
            val compare = previous.partners.isNotEmpty()
            if (saved != null && saved.owner != myId) {
                logd("Saved chat partners are not this account's, starting fresh")
            }

            val removedByUser = recentlyRemoved.current()
            val liveRetry = previous.retry
            val blockedByMe = if (compare || liveRetry.isNotEmpty()) readBlockedIds() else emptySet()
            fun ownDoing(partner: Long) =
                partner in removedByUser || partner in blockedByMe || OwnActions.explains(partner, null)

            val vanished = if (compare) {
                ConversationSnapshot.vanished(previous.partners, current).filterNot(::ownDoing)
            } else {
                emptyList()
            }
            val retryNow = liveRetry.filterNot(::ownDoing)
            // Live events first (older); the rest waits for the next check.
            val queue = LinkedHashSet<Long>().apply { addAll(retryNow); addAll(vanished) }.toList()
            val notNow = queue.drop(MAX_LOOKUPS_PER_CHECK).toSet()
            val stillRetry = LinkedHashSet(retryNow.filter { it in notNow })
            val vanishedLater = LinkedHashSet(vanished.filter { it in notNow && it !in retryNow })
            if (vanished.isNotEmpty()) logd("${vanished.size} chat partners vanished, checking")
            if (retryNow.isNotEmpty()) logd("Checking ${retryNow.size} partners from earlier delete events again")

            for (partner in queue.take(MAX_LOOKUPS_PER_CHECK)) {
                val fromLiveEvent = partner in retryNow
                val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)
                if (lookup is ProfileLookup.Unknown) {
                    if (fromLiveEvent) stillRetry += partner else vanishedLater += partner
                    continue
                }
                if (OwnActions.explains(partner, null)) continue
                when (decide(lookup, fromLiveEvent = fromLiveEvent, alreadyAlerted = isAlerted(partner))) {
                    BlockDecision.ALERT_BLOCKED ->
                        alertBlocked(partner, currentNames[partner] ?: previous.names[partner])
                    BlockDecision.ALERT_UNBLOCKED ->
                        alertUnblocked(partner, (lookup as? ProfileLookup.Visible)?.displayName)
                    BlockDecision.NOTHING -> {}
                }
            }

            storeLock.withLock {
                // Re-read: live events and alerts may have changed it during the lookups.
                val latest = ConversationSnapshot.forOwner(store.read(), myId)
                val removedNow = removedByUser + recentlyRemoved.current()
                val reappeared = if (compare) current - previous.partners else emptySet()
                val partners = (current + vanishedLater) - removedNow
                val retry = ((latest.retry - liveRetry) + stillRetry) - removedNow
                store.write(
                    Snapshot(
                        partners = partners,
                        alerted = latest.alerted - reappeared,
                        names = (latest.names + currentNames).filterKeys { it in partners || it in retry },
                        owner = myId,
                        retry = retry,
                    )
                )
            }
            if (!compare) logd("Saved ${current.size} chat partners for later block checks")
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loge("Background block check failed: ${e.message ?: "Unknown error"}")
            Logger.writeRaw(e.stackTraceToString())
            return false
        } finally {
            checkRunning.set(false)
        }
    }

    // ---- Alerts ----

    private suspend fun alertBlocked(profileId: Long, name: String?) {
        val id = profileId.toString()
        val displayName = formatName(profileId, name)
        setAlerted(profileId, true)
        GrindrPlus.managerLink.send(
            OutboxMessage.BlockEvent(
                profileId = id,
                displayName = displayName,
                isBlock = true,
                packageName = GrindrPlus.packageName,
            )
        )
        if (useToasts()) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Blocked by $displayName")
        } else {
            GrindrPlus.managerLink.send(
                OutboxMessage.Notification(
                    title = "Blocked by User",
                    message = "You have been blocked by user $displayName",
                    notificationId = 10000000 + (profileId % 10000000).toInt(),
                    channelId = BridgeService.CHANNEL_BLOCKS,
                    channelName = "Block Notifications",
                    channelDescription = "Notifications when users block you",
                    actionLabels = listOf("Copy ID"),
                    actionIntents = listOf("COPY"),
                    actionData = listOf(id, id),
                )
            )
        }
        logd("Blocked by $displayName")
    }

    private suspend fun alertUnblocked(profileId: Long, name: String?) {
        val id = profileId.toString()
        val displayName = formatName(profileId, name)
        setAlerted(profileId, false)
        GrindrPlus.managerLink.send(
            OutboxMessage.BlockEvent(
                profileId = id,
                displayName = displayName,
                isBlock = false,
                packageName = GrindrPlus.packageName,
            )
        )
        if (useToasts()) {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Unblocked by $displayName")
        } else {
            GrindrPlus.managerLink.send(
                OutboxMessage.Notification(
                    title = "Unblocked by $displayName",
                    message = "$displayName has unblocked you.",
                    notificationId = 20000000 + (profileId % 10000000).toInt(),
                    channelId = BridgeService.CHANNEL_UNBLOCKS,
                    channelName = "Unblock Notifications",
                    channelDescription = "Notifications when users unblock you",
                    actionLabels = listOf("Copy ID"),
                    actionIntents = listOf("COPY"),
                    actionData = listOf(id),
                )
            )
        }
        logd("Unblocked by $displayName")
    }

    /** `"Name (id)"`, or just the id when no usable name is known. */
    private fun formatName(profileId: Long, name: String?): String {
        val id = profileId.toString()
        val clean = cleanName(name)
        return if (clean == null || clean == id) id else "$clean ($id)"
    }

    // ---- Saved state ----

    /** This account's saved state, or null when the own id isn't known. */
    private suspend fun ownSnapshot(): Snapshot? {
        val myId = myIdOrNull() ?: return null
        return storeLock.withLock { ConversationSnapshot.forOwner(store.read(), myId) }
    }

    private suspend fun isAlerted(profileId: Long): Boolean =
        ownSnapshot()?.alerted.orEmpty().contains(profileId)

    private suspend fun savedName(profileId: Long): String? =
        ownSnapshot()?.names?.get(profileId)

    private suspend fun setAlerted(profileId: Long, alerted: Boolean) {
        val myId = myIdOrNull() ?: return
        storeLock.withLock {
            try {
                val saved = ConversationSnapshot.forOwner(store.read(), myId)
                val updated = if (alerted) saved.alerted + profileId else saved.alerted - profileId
                store.write(saved.copy(alerted = updated))
            } catch (e: Exception) {
                loge("Failed to save block alert state: ${e.message}")
            }
        }
    }

    /** A live delete event whose lookup got no answer: look the partner up at the next check. */
    private suspend fun rememberForRetry(partner: Long, myId: Long) {
        storeLock.withLock {
            try {
                val saved = ConversationSnapshot.forOwner(store.read(), myId)
                store.write(saved.copy(retry = saved.retry + partner))
            } catch (e: Exception) {
                loge("Failed to remember $partner for a later check: ${e.message}")
            }
        }
    }

    /**
     * The user removed these chat partners (deleted the chat, or blocked/unblocked through the
     * mod): drop them from the saved list now, so a later check doesn't see them "vanish".
     * Called from [OwnActions], often on Grindr's main thread: the file work goes to IO.
     */
    private fun forgetPartners(ids: Set<Long>) {
        recentlyRemoved.add(ids)
        scope.launch {
            storeLock.withLock {
                try {
                    val saved = store.read() ?: return@withLock
                    val updated = saved.withoutPartners(ids)
                    if (updated != saved) store.write(updated)
                } catch (e: Exception) {
                    loge("Failed to update saved chat partners: ${e.message}")
                }
            }
        }
    }

    // ---- Grindr's database (always called on IO) ----

    /** conversation_id to chat name. Null when the database can't be read. */
    private fun readChats(): Map<String, String?>? {
        return try {
            DatabaseHelper.query(
                "SELECT conversation_id, name FROM chat_conversations",
                place = DatabaseHelper.Place.CHATS
            )
                .mapNotNull { row ->
                    val conversationId = row["conversation_id"] as? String ?: return@mapNotNull null
                    conversationId to cleanName(row["name"] as? String)
                }
                .toMap()
        } catch (e: Exception) {
            loge("Error reading chat list: ${e.message}")
            null
        }
    }

    private fun chatName(conversationId: String): String? {
        return try {
            cleanName(
                DatabaseHelper.query(
                    "SELECT name FROM chat_conversations WHERE conversation_id = ?",
                    arrayOf(conversationId),
                    DatabaseHelper.Place.CHATS
                ).firstOrNull()?.get("name") as? String
            )
        } catch (e: Exception) {
            loge("Error fetching display name: ${e.message}")
            null
        }
    }

    private fun isBlockedByMe(profileId: Long): Boolean {
        return try {
            DatabaseHelper.query(
                "SELECT 1 FROM blocks WHERE profileId = ? LIMIT 1",
                arrayOf(profileId.toString())
            ).isNotEmpty()
        } catch (e: Exception) {
            loge("Error checking if user is blocked: ${e.message}")
            false
        }
    }

    private fun readBlockedIds(): Set<Long> {
        return try {
            DatabaseHelper.query("SELECT CAST(profileId AS TEXT) AS profileId FROM blocks")
                .mapNotNullTo(HashSet()) { row -> row["profileId"]?.toString()?.toLongOrNull() }
        } catch (e: Exception) {
            loge("Error reading blocks: ${e.message}")
            emptySet()
        }
    }

    private fun cleanName(name: String?): String? =
        name?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    // ---- Readiness and settings ----

    private fun isEnabled(): Boolean = try {
        Config.isHookEnabled(AntiBlock.NAME)
    } catch (_: Exception) {
        false
    }

    private fun useToasts(): Boolean = Config.get("anti_block_use_toasts", false) as Boolean

    private fun myIdOrNull(): Long? = GrindrPlus.myProfileId.toLongOrNull()

    private fun clientOrNull(): Client? = try {
        GrindrPlus.httpClient
    } catch (_: UninitializedPropertyAccessException) {
        null
    }

    private fun logd(message: String) = Logger.d(message, LogSource.HOOK, AntiBlock.NAME)
    private fun logw(message: String) = Logger.w(message, LogSource.HOOK, AntiBlock.NAME)
    private fun loge(message: String) = Logger.e(message, LogSource.HOOK, AntiBlock.NAME)
}
