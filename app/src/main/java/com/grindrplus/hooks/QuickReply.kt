package com.grindrplus.hooks

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.grindrplus.GrindrPlus
import com.grindrplus.core.GrindrSession
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.notify.ChatLine
import com.grindrplus.hooks.notify.ChatNotification
import com.grindrplus.hooks.notify.ReplyTracker
import com.grindrplus.hooks.notify.TapReplies
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookAdapter
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers.callMethod
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * Grindr builds chat notifications in two ways. The older one is a full conversation with a Reply button. The newer
 * one (used when the server sends a "version 2" push) is plain text, with a Reply button only if the server asks.
 * Taps never have one.
 *
 * This finishes all of them just before they are posted, so Android, Android Auto and other apps only ever see the
 * complete notification: a conversation, with the sender, the earlier messages, Reply and Mark as read. Chats use
 * the older kind's tag and id, so Grindr's own code sends the reply, shows it, and clears it.
 */
@SuppressLint("NewApi") // init() stops below Android 9, which the conversation features need.
class QuickReply : Hook(
    "Quick reply from notifications",
    "Reply to chats and taps from the notification, or by voice in Android Auto"
) {
    private companion object {
        /** Where AndroidX reads the kind of notification from; it must match the finished one. */
        const val COMPAT_TEMPLATE = "androidx.core.app.extra.COMPAT_TEMPLATE"
        const val COMPAT_MESSAGING_STYLE = "androidx.core.app.NotificationCompat\$MessagingStyle"
        const val SHOWS_USER_INTERFACE = "android.support.action.showsUserInterface"
        const val NOTIFICATION_MANAGER_COMPAT = "androidx.core.app.NotificationManagerCompat"

        /** Only a label: Grindr's receiver is named directly and doesn't look at the action. */
        const val REPLY_ACTION = "grindrplus.action.QUICK_REPLY"
        const val REPLY_TEXT = "key_text_reply"
        const val REPLY_CONVERSATION = "conversation_id"
        const val SENDER_ID = "sender_id"

        const val FROM_TAP = "grindrplus.from_tap"

        const val FAILED_TAG = "grindrplus_reply_failed"
        const val CHAT_CHANNEL = "id_grindr_notifications_channel_individual_v2"

        const val READ_ACTION = "grindrplus.action.MARK_AS_READ"
        const val READ_TAG = "grindrplus.read_tag"
        const val READ_ID = "grindrplus.read_id"

        /** Our note on each message: the id Grindr first gave it, which "unsend" refers to. */
        const val MESSAGE_ID = "grindrplus.message_id"

        /** Our mark on a tap's line. Grindr may copy it into the person's chat, where it doesn't belong. */
        const val TAP_LINE = "grindrplus.tap_line"

        /** Android shows at most this many lines of a conversation. */
        const val MAX_LINES = 25

        /** Android lists a posted notification a moment later, and may drop updates that come in a rush. */
        const val LISTING_DELAY_MS = 2_000L
    }

    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val replies = ReplyTracker()

    /** The reply each of Grindr's reply jobs is sending. */
    private val jobs = Collections.synchronizedMap(WeakHashMap<Any, ReplyTracker.Reply>())

    /** Chats being answered from a tap. The tap itself may already be gone: cars mark it as read first. */
    private val tapReplies by lazy {
        TapReplies(context.getSharedPreferences("grindrplus_quick_reply", Context.MODE_PRIVATE))
    }

    /** True when Grindr's own answer about each reply is seen, not only its notification. */
    @Volatile
    private var seesSendResult = false

    /** True when it is known which replies are being sent right now. */
    @Volatile
    private var seesReplies = false

    /** Who sent each tap, by notification id. */
    private val tappers = ConcurrentHashMap<Int, String>()

    /** Set while this class posts, so its own posts aren't looked at again. */
    private val posting = ThreadLocal<Boolean>()

    /** What was last posted for each chat. All reading, merging and posting happens under [lock]. */
    private class Posted(val notification: Notification, val at: Long)

    private val lock = Any()
    private val lastPosted = HashMap<String, Posted>()

    /** For the check after posting: it asks Android for notifications, which is too slow for the main thread. */
    private var worker: HandlerThread? = null
    @Volatile
    private var laterHandler: Handler? = null

    private val context: Context get() = GrindrPlus.context
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override fun init() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            logi("Quick reply needs Android 9 or newer; notifications stay as Grindr makes them")
            return
        }
        worker = HandlerThread("grindrplus-notify").apply { start() }.also { laterHandler = Handler(it.looper) }
        // Grindr posts through AndroidX. Android's own method is covered too, in case the AndroidX one was built
        // into its caller.
        Guard.step("AndroidX notification hook", ::loge) { hookNotify(findClass(NOTIFICATION_MANAGER_COMPAT)) }
        Guard.step("Android notification hook", ::loge) { hookNotify(NotificationManager::class.java) }
        Guard.step("cleared notification hook", ::loge) { hookCancel() }
        Guard.step("unsent message hook", ::loge) { hookUnsend() }
        Guard.step("send result hook", ::loge) { hookSendResult() }
        Guard.step("reply result hook", ::loge) { hookReplyResult() }
        Guard.step("reply button hook", ::loge) { hookReceiver() }
        Guard.step("tap sender hook", ::loge) { hookTapSender() }
        Guard.step("first message hook", ::loge) { hookFirstMessage() }
    }

    override fun cleanup() {
        hooks.forEach { it.unhook() }
        hooks.clear()
        laterHandler?.removeCallbacksAndMessages(null)
        laterHandler = null
        worker?.quitSafely()
        worker = null
    }

    // --- Before posting -----------------------------------------------------

    private fun hookNotify(owner: Class<*>) {
        val notify = owner.getDeclaredMethod(
            "notify", String::class.java, Int::class.javaPrimitiveType, Notification::class.java
        )
        hooks += notify.hook(HookStage.BEFORE) { param ->
            if (posting.get() == true) return@hook
            val original = param.argNullable<Notification>(2) ?: return@hook
            // Grindr's "you replied" update for a tap keeps the tap's channel, so the tag is looked at first.
            val older = param.argNullable<String>(0) == ChatNotification.TAG
            val tap = !older && ChatNotification.isTap(original.channelId)
            val conversation = (
                if (tap) tapConversation(original, param.arg(1))
                else ChatNotification.conversationId(
                    original.category, original.group, original.extras?.getString(SENDER_ID)
                )
                ) ?: return@hook

            // Two messages of one chat can arrive together: each has to see the other before it is posted.
            synchronized(lock) {
                try {
                    when {
                        tap -> finishTap(param, original, conversation)
                        older -> finishOlder(param, original, conversation)
                        else -> finishNewer(param, original, conversation)
                    }
                } catch (t: Throwable) {
                    // Grindr's own notification is posted as it was.
                    loge("Quick reply: left a notification as it was: ${t.javaClass.simpleName}: ${t.message}")
                    return@hook
                }
                if (postNow(param) && param.argNullable<String>(0) == ChatNotification.TAG) {
                    remember(conversation, param.arg(2))
                }
            }
        }
    }

    /** Posts here, so the lock covers it. Grindr sees the same outcome, errors included. True when it went out. */
    private fun postNow(param: HookAdapter<Any>): Boolean {
        posting.set(true)
        try {
            param.invokeOriginal()
            param.setResult(null)
            return true
        } catch (e: InvocationTargetException) {
            param.setThrowable(e.targetException ?: e)
            return false
        } finally {
            posting.remove()
        }
    }

    /** The older kind, or Grindr's "you replied" update: a conversation, but maybe made before the latest message. */
    private fun finishOlder(param: HookAdapter<Any>, original: Notification, conversation: String) {
        // A Right Now request has no conversation and no Reply. It gets the first, because Grindr adds the person's
        // next message to whatever is showing, but not the second: Grindr didn't mean it as a chat.
        val current = messagingStyle(original) ?: plainStyle(original)
        val last = current.messages.lastOrNull() ?: return
        // Someone can be named like the word Grindr uses for me, so it is mine only while a reply is being sent.
        if (isMine(last, current) && (!seesReplies || replies.isRunning(conversation))) {
            finishMyReply(param, original, conversation, current, last)
            return
        }

        val known = knownStyle(conversation)
        val currentMessages = current.messages.filterNot(::isTapLine)
        val knownMessages = known?.messages.orEmpty().filterNot(::isTapLine)
        val currentLines = currentMessages.map { line(it, current) }
        val knownLines = knownMessages.map { line(it, known!!) }
        val all = ChatNotification
            .inOrder(currentLines, knownLines, ChatNotification.missingFrom(currentLines, knownLines))
            .map { (isCurrent, i) -> if (isCurrent) currentMessages[i] else knownMessages[i] }
        val kept = ChatNotification.withoutRepeats(all.map { line(it, current) }).map { all[it] }
        val style = Notification.MessagingStyle(current.user)
        kept.takeLast(MAX_LINES).forEach { style.addMessage(it) }

        val builder = Notification.Builder.recoverBuilder(context, original.clone())
        if (hasReply(original)) setActions(builder, original, conversation, ChatNotification.TAG, param.arg(1))
        // Already shown in the newer format: no second alert for the same message.
        if (last !in kept) builder.setOnlyAlertOnce(true)
        param.setArg(2, build(builder, style).also { noteSender(it, conversation) })
    }

    /**
     * Grindr adds my reply to the first notification it finds for this person, which may be their tap while their
     * chat is showing too. It belongs to the chat when there is one, and to the tap otherwise.
     */
    private fun finishMyReply(
        param: HookAdapter<Any>, original: Notification, conversation: String,
        current: Notification.MessagingStyle, reply: Notification.MessagingStyle.Message,
    ) {
        if (!seesSendResult) replies.confirm(conversation, reply.text?.toString().orEmpty())
        val chat = activeChat(conversation)
        val tap = activeTap(conversation)
        if (chat == null && tap != null) {
            param.setArg(0, tap.tag)
            param.setArg(1, tap.id)
            return
        }
        if (tap != null) manager.cancel(tap.tag, tap.id)
        if (chat == null) return

        val known = knownStyle(conversation) ?: return
        val replyLine = line(reply, current)
        val style = Notification.MessagingStyle(known.user)
        known.messages.filterNot { line(it, known) == replyLine }.takeLast(MAX_LINES - 1).forEach { style.addMessage(it) }
        style.addMessage(reply)
        val builder = Notification.Builder.recoverBuilder(context, chat.notification.clone()).setOnlyAlertOnce(true)
        param.setArg(2, build(builder, style).also { noteSender(it, conversation) })
    }

    private fun plainStyle(n: Notification): Notification.MessagingStyle =
        Notification.MessagingStyle(me()).addMessage(text(n), n.`when`, sender(n))

    private fun finishNewer(param: HookAdapter<Any>, original: Notification, conversation: String) {
        val id = ChatNotification.notificationId(conversation)
        val messageId = param.arg<Int>(1)
        val hadReply = hasReply(original)
        // Works on a copy: rebuilding changes the notification it starts from.
        val builder = Notification.Builder.recoverBuilder(context, original.clone())
        setActions(builder, original, conversation, ChatNotification.TAG, id)

        val message = Notification.MessagingStyle.Message(text(original), original.`when`, sender(original))
            .apply { extras.putInt(MESSAGE_ID, messageId) }
        val earlier = knownStyle(conversation)
        val style = Notification.MessagingStyle(earlier?.user ?: me())
        val shownAt = ChatNotification.positionOf(lines(earlier), line(message, style))
        val repeated = shownAt >= 0
        // Shown by the older kind, which gives no id: note it, so unsending finds this message.
        if (repeated) earlier!!.messages[shownAt].extras.putInt(MESSAGE_ID, messageId)
        earlier?.messages.orEmpty().takeLast(MAX_LINES - 1).forEach { style.addMessage(it) }
        if (!repeated) style.addMessage(message)

        // Messages of one chat now share a notification, so each new one has to be allowed to alert.
        val finished = build(builder.setOnlyAlertOnce(repeated), style).also { noteSender(it, conversation) }
        param.setArg(0, ChatNotification.TAG)
        param.setArg(1, id)
        param.setArg(2, finished)
        logi("Quick reply: finished a newer-format chat notification (Reply was ${if (hadReply) "there" else "missing"})")
    }

    /** A tap keeps its own tag and id, which Grindr clears when the taps are opened. */
    private fun finishTap(param: HookAdapter<Any>, original: Notification, conversation: String) {
        val builder = Notification.Builder.recoverBuilder(context, original.clone())
            // How Grindr's reply update finds the notification it belongs to.
            .setGroup(conversation)
        setActions(builder, original, conversation, param.argNullable<String>(0), param.arg(1))
        val style = plainStyle(original).apply { messages.last().extras.putBoolean(TAP_LINE, true) }
        param.setArg(2, build(builder, style).also { noteSender(it, conversation) })
        logi("Quick reply: added Reply to a tap")
    }

    private fun text(n: Notification): CharSequence =
        n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: error("no text")

    private fun sender(n: Notification): Person = Person.Builder()
        .setName(n.extras.getCharSequence(Notification.EXTRA_TITLE))
        .setKey(n.extras.getString(SENDER_ID))
        .setIcon(n.getLargeIcon())
        .build()

    private fun me(): Person = Person.Builder().setName("You").build()

    /** Grindr clears a banned person's notifications by this, and leaves it off the older kind. */
    private fun noteSender(n: Notification, conversation: String) {
        val other = ChatNotification.other(conversation, ownId()) ?: return
        n.extras.putString(SENDER_ID, other)
    }

    // --- Reply and Mark as read ---------------------------------------------

    /** Reply goes to the same Grindr receiver as Grindr's own button, plus what Android Auto looks for. */
    private fun setActions(
        builder: Notification.Builder, original: Notification, conversation: String, tag: String?, id: Int
    ) {
        val grindrs = original.actions.orEmpty()
        val suggestions = grindrs.firstOrNull(::isReply)?.allowGeneratedReplies ?: true
        val others = grindrs.filterNot {
            isReply(it) || it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ
        }
        builder.setActions(
            *others.toTypedArray(), replyAction(conversation, suggestions, tag), readAction(conversation, tag, id)
        )
    }

    private fun replyAction(conversation: String, suggestions: Boolean, tag: String?): Notification.Action {
        val intent = receiverIntent(REPLY_ACTION, "$conversation/$tag")
            .putExtra(REPLY_CONVERSATION, conversation)
            .putExtra(FROM_TAP, tag != ChatNotification.TAG)
        val pending = PendingIntent.getBroadcast(
            context, conversation.hashCode(), intent,
            // Android has to add the typed text, so this can't be immutable.
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val label = getResource("chat_message_option_reply", "string")
            .takeIf { it != 0 }?.let(context::getString) ?: "Reply"
        val icon = getResource("ic_reply_icon", "drawable").takeIf { it != 0 } ?: android.R.drawable.ic_menu_send
        return Notification.Action.Builder(Icon.createWithResource(context, icon), label, pending)
            .addRemoteInput(RemoteInput.Builder(REPLY_TEXT).setLabel(label).build())
            .setAllowGeneratedReplies(suggestions)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .apply { extras.putBoolean(SHOWS_USER_INTERFACE, false) }
            .build()
    }

    /** Only clears the notification: the other person isn't told. */
    private fun readAction(conversation: String, tag: String?, id: Int): Notification.Action {
        val intent = receiverIntent(READ_ACTION, "$conversation/$tag").putExtra(READ_TAG, tag).putExtra(READ_ID, id)
        val pending = PendingIntent.getBroadcast(
            context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val icon = Icon.createWithResource(context, android.R.drawable.ic_menu_view)
        return Notification.Action.Builder(icon, "Mark as read", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .apply { extras.putBoolean(SHOWS_USER_INTERFACE, false) }
            .build()
    }

    /** [about] is never read; it keeps each chat's buttons separate, so one can't act on another chat. */
    private fun receiverIntent(action: String, about: String): Intent = Intent(action)
        .setClass(context, findClass(GrindrNames.name(K.QUICK_REPLY_RECEIVER)))
        .setData(Uri.fromParts("grindrplus-chat", about, null))

    private fun isReply(action: Notification.Action): Boolean =
        action.remoteInputs.orEmpty().any { it.resultKey == REPLY_TEXT }

    private fun hasReply(n: Notification): Boolean = n.actions.orEmpty().any(::isReply)

    /** Both buttons use Grindr's receiver, which Android can start at any time. Mark as read stops here. */
    private fun hookReceiver() {
        val onReceive = findClass(GrindrNames.name(K.QUICK_REPLY_RECEIVER))
            .getDeclaredMethod("onReceive", Context::class.java, Intent::class.java)
        hooks += onReceive.hook(HookStage.BEFORE) { param ->
            val intent = param.argNullable<Intent>(1) ?: return@hook
            if (intent.action != READ_ACTION &&
                RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_TEXT).isNullOrBlank()
            ) {
                // Grindr would send the word "null". Android always adds the text; another app may not.
                param.setResult(null)
                logw("Quick reply: a reply without text was ignored")
                return@hook
            }
            if (intent.action == REPLY_ACTION && intent.getBooleanExtra(FROM_TAP, false)) {
                intent.getStringExtra(REPLY_CONVERSATION)?.let(tapReplies::add)
            }
            if (intent.action != READ_ACTION) return@hook
            param.setResult(null)
            try {
                manager.cancel(intent.getStringExtra(READ_TAG), intent.getIntExtra(READ_ID, 0))
            } catch (t: Throwable) {
                loge("Quick reply: couldn't mark as read: ${t.message}")
            }
        }
    }

    // --- Taps ---------------------------------------------------------------

    /** The older kind of tap notification doesn't say who tapped. Grindr asks the tap for its id just before posting. */
    private fun hookTapSender() {
        if (!GrindrNames.has(K.QUICK_REPLY_TAP)) return
        findClass(GrindrNames.name(K.QUICK_REPLY_TAP)).hook("getNotificationId", HookStage.AFTER) { param ->
            try {
                val id = param.getResult() as? Int ?: return@hook
                tappers[id] = (callMethod(param.thisObject(), "getSenderId") as Long).toString()
            } catch (t: Throwable) {
                logw("Quick reply: can't tell who tapped: ${t.message}")
            }
        }.let(hooks::addAll)
    }

    private fun tapConversation(n: Notification, id: Int): String? {
        val tapper = n.extras?.getString(SENDER_ID)?.takeIf { it.isNotEmpty() && it != "0" } ?: tappers[id]
        return ChatNotification.between(ownId(), tapper)
    }

    private fun ownId(): String? = GrindrSession.ownProfileId()

    /**
     * Grindr's reply job stops when there is no conversation yet, though its next step would create one. For a reply
     * to a tap, answer with that one conversation instead.
     */
    private fun hookFirstMessage() {
        if (!GrindrNames.has(K.QUICK_REPLY_WORKER_FIND_CONVERSATION)) return
        val worker = findClass(GrindrNames.name(K.QUICK_REPLY_WORKER))
        val name = GrindrNames.name(K.QUICK_REPLY_WORKER_FIND_CONVERSATION)
        val find = worker.declaredMethods.single {
            it.name == name && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == worker && it.parameterTypes[1] == String::class.java
        }
        val details = findClass(GrindrNames.name(K.CHAT_DIRECT_CONVERSATION_META_DATA))
            .getConstructor(String::class.java, String::class.java, String::class.java)
        hooks += find.hook(HookStage.AFTER) { param ->
            if (param.throwable() != null || param.getResult() != null) return@hook
            try {
                // When Grindr had to wait for its server, the conversation is kept in the paused job instead.
                val conversation = param.argNullable<String>(1) ?: param.args()[2]?.let(::onlyText) ?: return@hook
                if (conversation !in tapReplies && activeTap(conversation) == null) return@hook
                val own = ownId() ?: return@hook
                val other = ChatNotification.other(conversation, own) ?: return@hook
                param.setResult(details.newInstance(conversation, own, other))
                logi("Quick reply: starting a chat to answer a tap")
            } catch (t: Throwable) {
                loge("Quick reply: couldn't start a chat to answer a tap: ${t.message}")
            }
        }
    }

    /** The value of [job]'s only text field. */
    private fun onlyText(job: Any): String? =
        job.javaClass.declaredFields.singleOrNull { it.type == String::class.java }
            ?.apply { isAccessible = true }?.get(job) as? String

    // --- What each chat shows -----------------------------------------------

    /**
     * The chat's conversation as last posted. Our own copy is used while the notification is showing, or was posted
     * so recently that Android may not list it yet; after a restart, Android's copy.
     */
    private fun knownStyle(conversation: String): Notification.MessagingStyle? {
        val active = activeChat(conversation)
        val posted = lastPosted[conversation]
        val fresh = posted != null && SystemClock.elapsedRealtime() - posted.at < LISTING_DELAY_MS
        if (active == null && !fresh) {
            lastPosted.remove(conversation)
            return null
        }
        return (posted?.notification ?: active?.notification)?.let(::messagingStyle)
    }

    private fun remember(conversation: String, notification: Notification) {
        lastPosted[conversation] = Posted(notification, SystemClock.elapsedRealtime())
        laterHandler?.postDelayed({ repostIfDropped(conversation) }, LISTING_DELAY_MS)
    }

    /** Android drops updates that come in a rush; if it dropped the last one, the newest message isn't showing. */
    private fun repostIfDropped(conversation: String) {
        try {
            synchronized(lock) {
                val now = SystemClock.elapsedRealtime()
                val chats = activeChats()
                // A swipe isn't seen anywhere else: forget every chat that isn't showing any more.
                lastPosted.entries.removeAll { (chat, posted) ->
                    now - posted.at >= LISTING_DELAY_MS && chats.none { it.notification.group == chat }
                }
                val posted = lastPosted[conversation] ?: return
                // Posted again since: that post has its own check coming.
                if (now - posted.at < LISTING_DELAY_MS) return
                val active = chats.firstOrNull { it.notification.group == conversation } ?: return
                val wanted = messagingStyle(posted.notification) ?: return
                val missing = ChatNotification.missingFrom(lines(messagingStyle(active.notification)), lines(wanted))
                if (missing.isEmpty()) return
                logd("Quick reply: posting a chat notification again, Android had dropped its last update")
                val builder = Notification.Builder.recoverBuilder(context, posted.notification.clone())
                post(active, build(builder.setOnlyAlertOnce(true), wanted))
            }
        } catch (t: Throwable) {
            loge("Quick reply: couldn't check a notification: ${t.message}")
        }
    }

    /**
     * A chat was cleared (opened, unsent, or marked as read): its lines must not come back. The clearing itself runs
     * under the lock, so it comes wholly before or after a new message is added and posted.
     */
    private fun hookCancel() {
        val cancel = NotificationManager::class.java.getDeclaredMethod(
            "cancel", String::class.java, Int::class.javaPrimitiveType
        )
        hooks += cancel.hook(HookStage.BEFORE) { param ->
            if (param.argNullable<String>(0) != ChatNotification.TAG) return@hook
            val id = param.arg<Int>(1)
            synchronized(lock) {
                try {
                    param.invokeOriginal()
                    param.setResult(null)
                } catch (e: InvocationTargetException) {
                    param.setThrowable(e.targetException ?: e)
                }
                lastPosted.keys.removeAll { ChatNotification.notificationId(it) == id }
            }
        }
    }

    // --- After a reply ------------------------------------------------------

    /** The step that sends a reply ends with yes or no. Used only for replies from notifications. */
    private fun hookSendResult() {
        if (!GrindrNames.has(K.QUICK_REPLY_SEND)) return
        val send = findClass(GrindrNames.name(K.QUICK_REPLY_SEND))
        val messageClass = findClass(GrindrNames.name(K.QUICK_REPLY_CHAT_MESSAGE))
        val message = send.declaredFields.filter { it.type == messageClass }.onEach { it.isAccessible = true }
        check(message.isNotEmpty()) { "no message in the send step" }
        send.hook("invokeSuspend", HookStage.AFTER) { param ->
            if (param.getResult() != true) return@hook
            try {
                val step = param.thisObject()
                val sent = message.firstNotNullOf { it.get(step) }
                val body = callMethod(callMethod(sent, "getContent"), "getBody") as? String
                val text = runCatching { JSONObject(body.orEmpty()).getString("text") }.getOrDefault("")
                replies.confirm(callMethod(sent, "getConversationId") as String, text, exact = true)
            } catch (t: Throwable) {
                loge("Quick reply: can't read a send result: ${t.message}")
            }
        }.let(hooks::addAll)
        seesSendResult = true
    }

    /**
     * Grindr only logs a reply that didn't go through, and the notification keeps showing "sending". Watches each
     * reply finish, and says so when it wasn't sent.
     */
    private fun hookReplyResult() {
        val worker = findClass(GrindrNames.name(K.QUICK_REPLY_WORKER))
        val startWork: Method = generateSequence<Class<*>>(worker) { it.superclass }
            .firstNotNullOf { type ->
                type.declaredMethods.firstOrNull { it.name == "startWork" && it.parameterCount == 0 }
            }
        hooks += startWork.hook(HookStage.BEFORE, { worker.isInstance(it.nullableThisObject()) }) { param ->
            val job = param.thisObject()
            replyInput(job)?.let { (conversation, text) -> jobs[job] = replies.begin(conversation, text) }
        }
        hooks += startWork.hook(HookStage.AFTER, { worker.isInstance(it.nullableThisObject()) }) { param ->
            val reply = jobs.remove(param.thisObject()) ?: return@hook
            val future = param.getResult()
            if (future == null) {
                replies.finish(reply)
                return@hook
            }
            try {
                val done = Runnable { onReplyFinished(reply, future) }
                callMethod(future, "addListener", done, Executor { it.run() })
            } catch (t: Throwable) {
                replies.finish(reply)
                loge("Quick reply: can't watch a reply: ${t.message}")
            }
        }
        seesReplies = true
    }

    private fun replyInput(job: Any): Pair<String, String>? = try {
        val values = callMethod(callMethod(job, "getInputData"), "getKeyValueMap") as Map<*, *>
        (values[REPLY_CONVERSATION] as? String)?.takeIf { it.isNotEmpty() }
            ?.let { it to (values[REPLY_TEXT] as? String).orEmpty() }
    } catch (t: Throwable) {
        logw("Quick reply: can't read a reply: ${t.message}")
        null
    }

    private fun onReplyFinished(reply: ReplyTracker.Reply, future: Any) {
        try {
            val confirmed = replies.finish(reply)
            // Stopped by Android: it is started again later, and needs the tap's note then.
            if (callMethod(future, "isCancelled") as Boolean) return
            tapReplies.remove(reply.conversationId)
            if (confirmed) {
                logi("Quick reply: a reply was sent")
                // An earlier failure in this chat is settled now.
                manager.cancel(FAILED_TAG, reply.conversationId.hashCode())
                return
            }
            synchronized(lock) {
                val showing = listOfNotNull(activeChat(reply.conversationId), activeTap(reply.conversationId))
                if (showing.isEmpty() && !seesSendResult) {
                    // Grindr updates only a notification that is still showing, so this doesn't tell us anything.
                    logd("Quick reply: a reply finished after its notification was gone")
                    return
                }
                logw("Quick reply: a reply may not have been sent")
                if (showing.isEmpty()) postFailure(reply)
                for (active in showing) {
                    val style = (if (active.tag == ChatNotification.TAG) knownStyle(reply.conversationId) else null)
                        ?: messagingStyle(active.notification)
                        ?: continue
                    style.addMessage("May not have sent: ${reply.text}", System.currentTimeMillis(), null as Person?)
                    val builder = Notification.Builder.recoverBuilder(context, active.notification.clone())
                    post(active, build(builder.setOnlyAlertOnce(true), style))
                }
            }
        } catch (t: Throwable) {
            loge("Quick reply: couldn't show a failed reply: ${t.message}")
        }
    }

    /** The notification I replied to is gone, so the failure needs its own. */
    private fun postFailure(reply: ReplyTracker.Reply) {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = Notification.Builder(context, CHAT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Your reply may not have been sent")
            .setContentText(reply.text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        posting.set(true)
        try {
            manager.notify(FAILED_TAG, reply.conversationId.hashCode(), notification)
        } finally {
            posting.remove()
        }
    }

    // --- Unsent messages ----------------------------------------------------

    /** Grindr removes an unsent message's notification by its first id, which finishing it replaced. */
    private fun hookUnsend() {
        findClass(GrindrNames.name(K.QUICK_REPLY_PUSH_PAYLOAD))
            .hook(GrindrNames.name(K.QUICK_REPLY_PUSH_PAYLOAD_GET_UNSEND_NOTIFICATION_ID), HookStage.AFTER) { param ->
                try {
                    val messageId = param.getResult() as? Int ?: return@hook
                    removeUnsent(messageId)?.let { param.setResult(it) }
                } catch (t: Throwable) {
                    loge("Quick reply: couldn't remove an unsent message: ${t.message}")
                }
            }
            .let(hooks::addAll)
    }

    /** The notification Grindr should remove instead, or null when there is nothing (more) for it to remove. */
    private fun removeUnsent(messageId: Int): Int? = synchronized(lock) {
        for (active in activeChats()) {
            val old = active.notification.group?.let(::knownStyle) ?: continue
            when (val plan = ChatNotification.unsend(lines(old), messageId)) {
                ChatNotification.Unsend.NotHere -> continue
                ChatNotification.Unsend.RemoveAll -> return active.id
                is ChatNotification.Unsend.Keep -> {
                    val style = Notification.MessagingStyle(old.user)
                    plan.positions.forEach { style.addMessage(old.messages[it]) }
                    val builder = Notification.Builder.recoverBuilder(context, active.notification.clone())
                    builder.setContentText(old.messages[plan.positions.last()].text)
                    post(active, build(builder.setOnlyAlertOnce(true), style))
                    return null
                }
            }
        }
        null
    }

    // --- Helpers ------------------------------------------------------------

    private fun activeChats(): List<StatusBarNotification> =
        manager.activeNotifications.filter { it.tag == ChatNotification.TAG }

    private fun activeChat(conversation: String): StatusBarNotification? =
        activeChats().firstOrNull { it.notification.group == conversation }

    private fun activeTap(conversation: String): StatusBarNotification? = manager.activeNotifications.firstOrNull {
        it.tag != ChatNotification.TAG && it.notification.group == conversation &&
            ChatNotification.isTap(it.notification.channelId)
    }

    private fun messagingStyle(n: Notification): Notification.MessagingStyle? =
        Notification.Builder.recoverBuilder(context, n.clone()).style as? Notification.MessagingStyle

    private fun isMine(message: Notification.MessagingStyle.Message, style: Notification.MessagingStyle): Boolean {
        val person = message.senderPerson ?: return true
        return person.key == style.user.key && person.name?.toString() == style.user.name?.toString()
    }

    private fun isTapLine(message: Notification.MessagingStyle.Message): Boolean = message.extras.getBoolean(TAP_LINE)

    private fun lines(style: Notification.MessagingStyle?): List<ChatLine> =
        style?.messages.orEmpty().map { line(it, style!!) }

    private fun line(message: Notification.MessagingStyle.Message, style: Notification.MessagingStyle) = ChatLine(
        text = message.text?.toString().orEmpty(),
        timestamp = message.timestamp,
        messageId = if (message.extras.containsKey(MESSAGE_ID)) message.extras.getInt(MESSAGE_ID) else null,
        fromMe = isMine(message, style),
    )

    private fun build(builder: Notification.Builder, style: Notification.MessagingStyle): Notification =
        builder.setStyle(style).build().apply {
            // Otherwise Grindr's AndroidX code still takes this for the plain-text kind and drops the history.
            extras.putString(COMPAT_TEMPLATE, COMPAT_MESSAGING_STYLE)
            extras.remove(Notification.EXTRA_BIG_TEXT)
        }

    /** Call with [lock] held. */
    private fun post(active: StatusBarNotification, notification: Notification) {
        posting.set(true)
        try {
            manager.notify(active.tag, active.id, notification)
        } finally {
            posting.remove()
        }
        if (active.tag != ChatNotification.TAG) return
        active.notification.group?.let { lastPosted[it] = Posted(notification, SystemClock.elapsedRealtime()) }
    }
}
