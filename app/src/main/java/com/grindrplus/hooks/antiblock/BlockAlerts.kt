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
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tells the user when someone blocks (or unblocks) them. Two paths:
 * - Live: Grindr's `chat.v1.conversation.delete` event while the app is open.
 * - Background: on app resume (at most every 2 minutes, plus once shortly after start),
 *   the saved list of chat partners is compared with the current one. Partners who
 *   vanished get a background profile lookup; only a profile that is no longer
 *   visible produces an alert. This path never sends "unblocked".
 * The user's own deletes, blocks and unblocks (see [OwnActions]) never alert. Before a "blocked" alert the
 * server's list of the user's own blocks is checked too.
 */
object BlockAlerts {
    private const val DELETE_EVENT = "chat.v1.conversation.delete"
    private const val FIRST_CHECK_DELAY_MS = 20_000L
    private const val CHECK_INTERVAL_MS = 120_000L
    private const val MAX_LOOKUPS_PER_CHECK = 10
    private const val SNAPSHOT_FILE = "grindrplus_chat_partners.json"
    /** Most delete events kept in memory while the own id isn't known yet. */
    private const val MAX_EARLY_EVENTS = 50
    /** How long a partner the user removed is kept out of the saved list in memory. */
    private const val REMOVED_MEMORY_MS = 10 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val checkRunning = AtomicBoolean(false)
    private val storeLock = Mutex()
    private lateinit var store: SnapshotStore
    /** Conversations from delete events that came before the own id was known. */
    private val earlyEvents = LinkedHashSet<String>()
    /**
     * Partners after the first one in an event with several chats. Such an event is mostly the user clearing chats on
     * another device, so for these only a block is worth an alert, never "unblocked".
     */
    private val onlyBlocks = ConcurrentHashMap.newKeySet<Long>()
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
        } catch (e: Throwable) {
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
            } catch (e: Throwable) {
                // Errors too: Grindr's classes can differ from what is expected, and nothing catches them above.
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
            logd("Own profile id not known yet, keeping the delete event for the first check")
            keepEarlyEvents(conversationIds)
            return
        }

        val partners = conversationIds
            .mapNotNull { id -> ConversationSnapshot.partnerOf(id, myId)?.let { id to it } }
            .distinctBy { (_, partner) -> partner }
        if (partners.isEmpty()) {
            logd("Skipping delete event without a one-to-one chat partner")
            return
        }
        onlyBlocks.remove(partners.first().second)
        partners.drop(1).forEach { (_, partner) -> onlyBlocks.add(partner) }
        partners.take(MAX_LOOKUPS_PER_CHECK).forEach { (conversationId, partner) ->
            handleRemoved(conversationId, partner, myId)
        }
        partners.drop(MAX_LOOKUPS_PER_CHECK).forEach { (conversationId, partner) ->
            if (!OwnActions.explains(partner, conversationId)) rememberForRetry(partner, myId)
        }
    }

    private suspend fun handleRemoved(conversationId: String, partner: Long, myId: Long) {
        if (OwnActions.explains(partner, conversationId)) {
            logd("Chat with $partner was removed by the user, no alert")
            return
        }
        if (isBlockedByMe(partner) == true) return

        val client = clientOrNull() ?: run {
            logd("Server client not ready yet, checking $partner at the next background check")
            rememberForRetry(partner, myId)
            return
        }

        val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)
        if (myIdOrNull() != myId) return // another account now: the answer isn't about its chats
        if (lookup is ProfileLookup.Unknown) {
            // Never drop the event: the chat stays (Anti Block), so only a retry can catch it.
            logd("No answer for $partner, checking again at the next background check")
            rememberForRetry(partner, myId)
            return
        }
        when (decide(lookup, fromLiveEvent = partner !in onlyBlocks, alreadyAlerted = isAlerted(partner))) {
            BlockDecision.ALERT_BLOCKED -> {
                // Someone the user blocked can't be seen either, and only the server knows every block.
                val serverBlocks = client.blockedIdsOrNull(CallPriority.BACKGROUND)
                val explained = OwnActions.explains(partner, conversationId)
                when (ownDoing(explained, isBlockedByMe(partner), serverBlocks, partner)) {
                    true -> logd("$partner was blocked by the user, no alert")
                    null -> rememberForRetry(partner, myId)
                    false -> if (myIdOrNull() == myId) alertBlocked(partner, chatName(conversationId) ?: savedName(partner))
                }
            }
            BlockDecision.ALERT_UNBLOCKED ->
                alertUnblocked(partner, (lookup as? ProfileLookup.Visible)?.displayName)
            BlockDecision.NOTHING -> {}
        }
    }

    private fun keepEarlyEvents(conversationIds: List<String>) = synchronized(earlyEvents) {
        // Judged now: what the user just did is forgotten after a minute.
        conversationIds.filterNot { OwnActions.explainsDelete(it, null) }
            .forEach { if (earlyEvents.size < MAX_EARLY_EVENTS) earlyEvents += it }
    }

    private fun takeEarlyEvents(): List<String> = synchronized(earlyEvents) {
        earlyEvents.toList().also { earlyEvents.clear() }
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

            takeEarlyEvents().mapNotNull { ConversationSnapshot.partnerOf(it, myId) }.distinct()
                .forEach { rememberForRetry(it, myId) }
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
            val blockedByMe = if (compare || liveRetry.isNotEmpty()) {
                // Can't be read: nothing was saved yet, so the next check compares the same lists again.
                readBlockedIds() ?: return false
            } else {
                emptySet()
            }
            fun knownOwnDoing(partner: Long) =
                partner in removedByUser || partner in blockedByMe || OwnActions.explains(partner, null)

            val vanished = if (compare) {
                ConversationSnapshot.vanished(previous.partners, current).filterNot(::knownOwnDoing)
            } else {
                emptyList()
            }
            val retryNow = liveRetry.filterNot(::knownOwnDoing)
            // Live events first (older); the rest waits for the next check.
            val queue = LinkedHashSet<Long>().apply { addAll(retryNow); addAll(vanished) }.toList()
            val notNow = queue.drop(MAX_LOOKUPS_PER_CHECK).toSet()
            val stillRetry = LinkedHashSet(retryNow.filter { it in notNow })
            val vanishedLater = LinkedHashSet(vanished.filter { it in notNow && it !in retryNow })
            if (vanished.isNotEmpty()) logd("${vanished.size} chat partners vanished, checking")
            if (retryNow.isNotEmpty()) logd("Checking ${retryNow.size} partners from earlier delete events again")

            // Fetched once, and only when an alert is about to be sent.
            var askedServer = false
            var serverBlocks: Set<Long>? = null

            for (partner in queue.take(MAX_LOOKUPS_PER_CHECK)) {
                val fromLiveEvent = partner in retryNow
                val lookup = client.getProfile(partner.toString(), CallPriority.BACKGROUND)
                if (myIdOrNull() != myId) return false // another account now: nothing here is about its chats
                if (lookup is ProfileLookup.Unknown) {
                    if (fromLiveEvent) stillRetry += partner else vanishedLater += partner
                    continue
                }
                if (OwnActions.explains(partner, null)) continue
                val mayBeUnblock = fromLiveEvent && partner !in onlyBlocks
                when (decide(lookup, fromLiveEvent = mayBeUnblock, alreadyAlerted = isAlerted(partner))) {
                    BlockDecision.ALERT_BLOCKED -> {
                        if (!askedServer) {
                            askedServer = true
                            serverBlocks = client.blockedIdsOrNull(CallPriority.BACKGROUND)
                            if (myIdOrNull() != myId) return false
                        }
                        val explained = OwnActions.explains(partner, null)
                        when (ownDoing(explained, isBlockedByMe(partner), serverBlocks, partner)) {
                            true -> logd("$partner was blocked by the user, no alert")
                            null -> if (fromLiveEvent) stillRetry += partner else vanishedLater += partner
                            false -> alertBlocked(partner, currentNames[partner] ?: previous.names[partner])
                        }
                    }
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
        } catch (e: Throwable) {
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

    /** This account's saved state, or null when the own id isn't known or the file can't be read. */
    private suspend fun ownSnapshot(): Snapshot? {
        val myId = myIdOrNull() ?: return null
        return try {
            storeLock.withLock { ConversationSnapshot.forOwner(store.read(), myId) }
        } catch (e: IOException) {
            loge("Failed to read block alert state: ${e.message}")
            null
        }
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

    /** Whether Grindr's own table has a block of [profileId]. Null when it can't be read. */
    private fun isBlockedByMe(profileId: Long): Boolean? {
        return try {
            DatabaseHelper.query(
                "SELECT 1 FROM blocks WHERE profileId = ? LIMIT 1",
                arrayOf(profileId.toString())
            ).isNotEmpty()
        } catch (e: Exception) {
            loge("Error checking if user is blocked: ${e.message}")
            null
        }
    }

    /** Everyone in Grindr's own block table. Null when it can't be read. */
    private fun readBlockedIds(): Set<Long>? {
        return try {
            DatabaseHelper.query("SELECT CAST(profileId AS TEXT) AS profileId FROM blocks")
                .mapNotNullTo(HashSet()) { row -> row["profileId"]?.toString()?.toLongOrNull() }
        } catch (e: Exception) {
            loge("Error reading blocks: ${e.message}")
            null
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
