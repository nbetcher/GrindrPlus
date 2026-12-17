package com.grindrplus.hooks

import com.grindrplus.commands.CommandHandler
import com.grindrplus.core.Config
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.core.loge
import com.grindrplus.utils.Hook
import com.grindrplus.utils.HookStage
import com.grindrplus.utils.hook
import de.robv.android.xposed.XposedHelpers.getObjectField
import org.json.JSONObject

class ChatTerminal : Hook(
    "Chat terminal",
    "Create a chat terminal to execute commands"
) {
    private val chatMessageHandler get() = GrindrNames.name(K.CHAT_MESSAGE_HANDLER) // search for '(chatMessageMetaData, "chatMessageMetaData")'

    override fun init() {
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
}