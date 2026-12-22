package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.commands.CommandHandler
import com.grindrplus.core.Config
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.loge
import com.grindrplus.core.logw
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.grindrUnit
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.getLongField
import de.robv.android.xposed.XposedHelpers.getObjectField
import org.json.JSONObject

class ChatTerminal : Hook(
    "Chat terminal",
    "Create a chat terminal to execute commands"
) {
    private val chatMessageHandler get() = GrindrNames.name(K.CHAT_MESSAGE_HANDLER) // search for '(chatMessageMetaData, "chatMessageMetaData")'

    override fun init() {
        // By every name a path reads: with one missing it would fail halfway and the command would be sent as text.
        when {
            oldPathKeys.all { GrindrNames.has(it) } -> initOld()
            typedPathKeys.all { GrindrNames.has(it) } -> initTyped()
            else -> logw("Chat terminal is off: this Grindr version's chat names weren't all found")
        }
    }

    private val oldPathKeys get() = listOf(
        K.CHAT_MESSAGE_HANDLER,
        K.CHAT_MESSAGE_HANDLER_SEND_MESSAGE,
        K.CHAT_MESSAGE_HANDLER_SEND_MESSAGE_META_DATA,
        K.CHAT_MESSAGE_META_DATA_CHAT_MESSAGE,
        K.CHAT_CHAT_MESSAGE_CONTENT,
        K.CHAT_MESSAGE_CONTENT_SENDER,
        K.CHAT_MESSAGE_CONTENT_RECIPIENT,
        K.CHAT_MESSAGE_CONTENT_BODY,
    )

    private val typedPathKeys get() = listOf(
        K.CHAT_OUTGOING_MESSAGE_SENDER,
        K.CHAT_OUTGOING_MESSAGE_SENDER_SEND,
        K.CHAT_OUTGOING_MESSAGE_SENDER_SEND_MESSAGE,
        K.CHAT_OUTGOING_MESSAGE_CONTENT,
        K.CHAT_OUTGOING_MESSAGE_CONTENT_BODY,
        K.CHAT_OUTGOING_MESSAGE_BODY_TEXT,
        K.CHAT_OUTGOING_MESSAGE_SENDER_ID,
        K.CHAT_OUTGOING_MESSAGE_RECIPIENT_ID,
    )

    // 26.0.1: today's hook, unchanged.
    private fun initOld() {
        findClass(chatMessageHandler).hook(GrindrNames.name(K.CHAT_MESSAGE_HANDLER_SEND_MESSAGE), HookStage.BEFORE) { param ->
            try {
                val message = getObjectField(param.arg(GrindrNames.arg(K.CHAT_MESSAGE_HANDLER_SEND_MESSAGE_META_DATA)), GrindrNames.name(K.CHAT_MESSAGE_META_DATA_CHAT_MESSAGE))
                val content = getObjectField(message, GrindrNames.name(K.CHAT_CHAT_MESSAGE_CONTENT))
                val sender = getObjectField(content, GrindrNames.name(K.CHAT_MESSAGE_CONTENT_SENDER)) as? String ?: return@hook
                val recipient = getObjectField(content, GrindrNames.name(K.CHAT_MESSAGE_CONTENT_RECIPIENT)) as? String ?: return@hook
                val body = getObjectField(content, GrindrNames.name(K.CHAT_MESSAGE_CONTENT_BODY)) as? String ?: return@hook
                val messageBody = JSONObject(body)
                if (!messageBody.has("text")) return@hook // Ignore non-text messages
                val text = messageBody.getString("text")

                val commandPrefix = Config.get("command_prefix", "/") as? String ?: "/"
                if (commandPrefix.isEmpty() || !text.startsWith(commandPrefix)) return@hook

                // Only a message that is a known command is kept out of the chat; anything
                // else that happens to start with the prefix is sent as normal.
                val handled = CommandHandler(sender, recipient).handle(text.substring(commandPrefix.length))
                if (handled) param.setResult(null)
            } catch (t: Throwable) {
                loge("Chat terminal error: ${t.message}")
            }
        }
    }

    // Newer Grindr: every typed message passes through one "save as sending, then send" step. A known
    // command is kept out of the chat by answering that step with Grindr's own "done" value.
    private fun initTyped() {
        val unit = grindrUnit(GrindrPlus.classLoader) ?: run {
            loge("Chat terminal: can't stop messages on this Grindr version; commands stay off")
            return
        }
        val messageIndex = GrindrNames.arg(K.CHAT_OUTGOING_MESSAGE_SENDER_SEND_MESSAGE)
        findClass(GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_SENDER))
            .hook(GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_SENDER_SEND), HookStage.BEFORE) { param ->
                try {
                    // Only the send step itself is answered (another method may share its short name).
                    if (!param.returns(Any::class.java)) return@hook
                    // Null when Grindr resumes its own paused call: not a new message.
                    val message = param.args().getOrNull(messageIndex) ?: return@hook
                    val content = getObjectField(message, GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_CONTENT)) ?: return@hook
                    val body = getObjectField(content, GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_CONTENT_BODY)) ?: return@hook
                    // The text is only set for text messages.
                    val text = getObjectField(body, GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_BODY_TEXT)) as? String
                        ?: return@hook

                    val commandPrefix = Config.get("command_prefix", "/") as? String ?: "/"
                    if (commandPrefix.isEmpty() || !text.startsWith(commandPrefix)) return@hook

                    val ownId = getLongField(message, GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_SENDER_ID)).toString()
                    val otherId = getLongField(message, GrindrNames.name(K.CHAT_OUTGOING_MESSAGE_RECIPIENT_ID)).toString()
                    // Same order as on 26.0.1: (own id, other person's id).
                    val handled = CommandHandler(ownId, otherId).handle(text.substring(commandPrefix.length))
                    if (handled) param.setResult(unit)
                } catch (t: Throwable) {
                    loge("Chat terminal error: ${t.message}")
                }
            }
    }
}