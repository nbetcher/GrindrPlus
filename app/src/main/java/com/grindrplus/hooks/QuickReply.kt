package com.grindrplus.hooks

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
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import com.grindrplus.GrindrPlus
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.logd
import com.grindrplus.core.loge
import com.grindrplus.core.logi
import com.grindrplus.core.logw
import com.grindrplus.hooks.notify.ChatLine
import com.grindrplus.hooks.notify.ChatNotification
import com.grindrplus.hooks.notify.ReplyTracker
import com.grindrplus.utils.Guard
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookAdapter
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers.callMethod
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.Executor

/**
 * Grindr builds chat notifications in two ways. The older one is a full conversation with a Reply button. The newer
 * one (used when the server sends a "version 2" push) is plain text, with a Reply button only if the server asks.
 *
 * This finishes the newer kind just before it is posted, so Android, Android Auto and other apps only ever see the
 * complete notification: a conversation, with the sender, the earlier messages and Reply. It is posted under the
 * same tag and id as the older kind, so Grindr's own code sends the reply, shows it, and clears it.
 */
class QuickReply : Hook(
    "Quick reply from notifications",
    "Adds a Reply button to chat notifications that arrive without one"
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

        /** Our note on each message: the id Grindr first gave it, which "unsend" refers to. */
        const val MESSAGE_ID = "grindrplus.message_id"

        /** Android shows at most this many lines of a conversation. */
        const val MAX_LINES = 25
    }

    private val replies = ReplyTracker()
    private val hooks = ArrayList<XC_MethodHook.Unhook>()

    /** Set while this class posts, so its own posts aren't looked at again. */
    private val posting = ThreadLocal<Boolean>()

    /** The last "you replied" update seen, so the second hook doesn't count the same post again. */
    @Volatile
    private var lastReplyUpdate = WeakReference<Notification>(null)

    private val context: Context get() = GrindrPlus.context
    private val manager get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override fun init() {
        // Grindr posts through AndroidX. Android's own method is covered too, in case the AndroidX one was built
        // into its caller; a notification that is already finished passes the second time untouched.
        Guard.step("AndroidX notification hook", ::loge) { hookNotify(findClass(NOTIFICATION_MANAGER_COMPAT)) }
        Guard.step("Android notification hook", ::loge) { hookNotify(NotificationManager::class.java) }
        Guard.step("unsent message hook", ::loge) { hookUnsend() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Guard.step("reply result hook", ::loge) { hookReplyResult() }
        }
    }

    override fun cleanup() {
        hooks.forEach { it.unhook() }
        hooks.clear()
    }

    // --- Before posting -----------------------------------------------------

    private fun hookNotify(owner: Class<*>) {
        val notify = owner.getDeclaredMethod(
            "notify", String::class.java, Int::class.javaPrimitiveType, Notification::class.java
        )
        hooks += notify.hook(HookStage.BEFORE) { param ->
            if (posting.get() == true) return@hook
            try {
                beforePost(param)
            } catch (t: Throwable) {
                // Grindr's own notification is posted as it was.
                loge("Quick reply: left a notification as it was: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun beforePost(param: HookAdapter<Any>) {
        val original = param.argNullable<Notification>(2) ?: return
        val group = original.group
        if (param.argNullable<String>(0) == ChatNotification.TAG) {
            // Built the older way (or finished here already): complete as it is.
            if (group != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                lastReplyUpdate.get() !== original && endsWithMyReply(original)
            ) {
                lastReplyUpdate = WeakReference(original)
                replies.confirm(group)
            }
            return
        }
        val conversation = ChatNotification.conversationId(
            original.category, group, original.extras.getString(SENDER_ID)
        ) ?: return

        val hadReply = hasReply(original)
        val finished = finish(original, conversation, messageId = param.arg(1), hadReply)
        param.setArg(0, ChatNotification.TAG)
        param.setArg(1, ChatNotification.notificationId(conversation))
        param.setArg(2, finished)
        logi("Quick reply: finished a newer-format chat notification (Reply was ${if (hadReply) "there" else "missing"})")
    }

    /** Works on a copy: rebuilding changes the notification it starts from. */
    private fun finish(original: Notification, conversation: String, messageId: Int, hadReply: Boolean): Notification {
        val builder = Notification.Builder.recoverBuilder(context, original.clone())
        if (!hadReply) builder.addAction(replyAction(conversation))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return builder.build()

        val text = original.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: original.extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: return builder.build()
        val sender = Person.Builder()
            .setName(original.extras.getCharSequence(Notification.EXTRA_TITLE))
            .setKey(original.extras.getString(SENDER_ID))
            .setIcon(original.getLargeIcon())
            .build()

        val earlier = activeChat(conversation)?.let { messagingStyle(it.notification) }
        val history = earlier?.messages.orEmpty()
        val repeated = ChatNotification.alreadyShown(
            lines(earlier), ChatLine(text.toString(), original.`when`, messageId)
        )
        val style = Notification.MessagingStyle(earlier?.user ?: Person.Builder().setName("You").build())
        history.takeLast(MAX_LINES - 1).forEach { style.addMessage(it) }
        if (!repeated) {
            style.addMessage(
                Notification.MessagingStyle.Message(text, original.`when`, sender)
                    .apply { extras.putInt(MESSAGE_ID, messageId) }
            )
        }
        // Messages of one chat now share a notification, so each new one has to be allowed to alert.
        return build(builder.setOnlyAlertOnce(repeated), style)
    }

    private fun replyAction(conversation: String): Notification.Action {
        val intent = Intent(REPLY_ACTION)
            .setClass(context, findClass(GrindrNames.name(K.QUICK_REPLY_RECEIVER)))
            // Never read; it keeps each chat's reply separate, so a reply can't go to another chat.
            .setData(Uri.fromParts("grindrplus-reply", conversation, null))
            .putExtra(REPLY_CONVERSATION, conversation)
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
            .setAllowGeneratedReplies(true)
            .apply {
                extras.putBoolean(SHOWS_USER_INTERFACE, false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                }
            }
            .build()
    }

    private fun hasReply(n: Notification): Boolean =
        n.actions.orEmpty().any { action -> action.remoteInputs.orEmpty().any { it.resultKey == REPLY_TEXT } }

    // --- After a reply ------------------------------------------------------

    /**
     * Grindr only logs a reply that didn't go through, and the notification keeps showing "sending". Watches each
     * reply finish, and says so on the notification when Grindr never showed it as sent.
     */
    @RequiresApi(Build.VERSION_CODES.P)
    private fun hookReplyResult() {
        val worker = findClass(GrindrNames.name(K.QUICK_REPLY_WORKER))
        val startWork: Method = generateSequence<Class<*>>(worker) { it.superclass }
            .firstNotNullOf { type ->
                type.declaredMethods.firstOrNull { it.name == "startWork" && it.parameterCount == 0 }
            }
        hooks += startWork.hook(HookStage.BEFORE, { worker.isInstance(it.nullableThisObject()) }) { param ->
            replyInput(param.thisObject())?.let { (conversation, _) -> replies.begin(conversation) }
        }
        hooks += startWork.hook(HookStage.AFTER, { worker.isInstance(it.nullableThisObject()) }) { param ->
            val (conversation, text) = replyInput(param.thisObject()) ?: return@hook
            val future = param.getResult()
            if (future == null) {
                replies.finish(conversation)
                return@hook
            }
            try {
                val done = Runnable { onReplyFinished(conversation, text, future) }
                callMethod(future, "addListener", done, Executor { it.run() })
            } catch (t: Throwable) {
                replies.finish(conversation)
                loge("Quick reply: can't watch a reply: ${t.message}")
            }
        }
    }

    private fun replyInput(worker: Any): Pair<String, String>? = try {
        val values = callMethod(callMethod(worker, "getInputData"), "getKeyValueMap") as Map<*, *>
        (values[REPLY_CONVERSATION] as? String)?.takeIf { it.isNotEmpty() }
            ?.let { it to (values[REPLY_TEXT] as? String).orEmpty() }
    } catch (t: Throwable) {
        logw("Quick reply: can't read a reply: ${t.message}")
        null
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun onReplyFinished(conversation: String, text: String, future: Any) {
        try {
            val confirmed = replies.finish(conversation)
            // Stopped by Android: it is started again later.
            if (callMethod(future, "isCancelled") as Boolean) return
            if (confirmed) {
                logi("Quick reply: a reply was sent")
                return
            }
            val active = activeChat(conversation)
            if (active == null) {
                // Grindr updates only a notification that is still showing, so this doesn't tell us anything.
                logd("Quick reply: a reply finished after its notification was gone")
                return
            }
            logw("Quick reply: a reply may not have been sent")
            val builder = Notification.Builder.recoverBuilder(context, active.notification)
            val style = builder.style as? Notification.MessagingStyle ?: return
            style.addMessage("May not have sent: $text", System.currentTimeMillis(), null as Person?)
            post(active, build(builder.setOnlyAlertOnce(true), style))
        } catch (t: Throwable) {
            loge("Quick reply: couldn't show a failed reply: ${t.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun endsWithMyReply(n: Notification): Boolean {
        val style = messagingStyle(n) ?: return false
        return style.messages.lastOrNull()?.let { isMine(it, style) } == true
    }

    // --- Unsent messages ----------------------------------------------------

    /** Grindr removes an unsent message's notification by its first id, which finishing it replaced. */
    private fun hookUnsend() {
        findClass(GrindrNames.name(K.QUICK_REPLY_PUSH_PAYLOAD))
            .hook(GrindrNames.name(K.QUICK_REPLY_PUSH_PAYLOAD_GET_UNSEND_NOTIFICATION_ID), HookStage.AFTER) { param ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return@hook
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
    @RequiresApi(Build.VERSION_CODES.P)
    private fun removeUnsent(messageId: Int): Int? {
        for (active in activeChats()) {
            val builder = Notification.Builder.recoverBuilder(context, active.notification)
            val old = builder.style as? Notification.MessagingStyle ?: continue
            when (val plan = ChatNotification.unsend(lines(old), messageId)) {
                ChatNotification.Unsend.NotHere -> continue
                ChatNotification.Unsend.RemoveAll -> return active.id
                is ChatNotification.Unsend.Keep -> {
                    val style = Notification.MessagingStyle(old.user)
                    plan.positions.forEach { style.addMessage(old.messages[it]) }
                    builder.setContentText(old.messages[plan.positions.last()].text)
                    post(active, build(builder.setOnlyAlertOnce(true), style))
                    return null
                }
            }
        }
        return null
    }

    // --- Helpers ------------------------------------------------------------

    private fun activeChats(): List<StatusBarNotification> =
        manager.activeNotifications.filter { it.tag == ChatNotification.TAG }

    private fun activeChat(conversation: String): StatusBarNotification? =
        activeChats().firstOrNull { it.notification.group == conversation }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun messagingStyle(n: Notification): Notification.MessagingStyle? =
        Notification.Builder.recoverBuilder(context, n.clone()).style as? Notification.MessagingStyle

    @RequiresApi(Build.VERSION_CODES.P)
    private fun isMine(message: Notification.MessagingStyle.Message, style: Notification.MessagingStyle): Boolean {
        val person = message.senderPerson ?: return true
        return person.key == style.user.key && person.name?.toString() == style.user.name?.toString()
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun lines(style: Notification.MessagingStyle?): List<ChatLine> = style?.messages.orEmpty().map {
        ChatLine(
            text = it.text?.toString().orEmpty(),
            timestamp = it.timestamp,
            messageId = if (it.extras.containsKey(MESSAGE_ID)) it.extras.getInt(MESSAGE_ID) else null,
            fromMe = isMine(it, style!!),
        )
    }

    private fun build(builder: Notification.Builder, style: Notification.MessagingStyle): Notification =
        builder.setStyle(style).build().apply {
            // Otherwise Grindr's AndroidX code still takes this for the plain-text kind and drops the history.
            extras.putString(COMPAT_TEMPLATE, COMPAT_MESSAGING_STYLE)
            extras.remove(Notification.EXTRA_BIG_TEXT)
        }

    private fun post(active: StatusBarNotification, notification: Notification) {
        posting.set(true)
        try {
            manager.notify(active.tag, active.id, notification)
        } finally {
            posting.remove()
        }
    }
}
