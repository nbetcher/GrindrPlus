package com.grindrplus.hooks

import com.grindrplus.commands.CommandHandler
import com.grindrplus.core.Config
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
    private val chatMessageHandler = "fo.k" // search for '(chatMessageMetaData, "chatMessageMetaData")'

    override fun init() {
        findClass(chatMessageHandler).hook("l", HookStage.BEFORE) { param ->
            try {
                val message = getObjectField(param.arg(0), "chatMessage")
                val content = getObjectField(message, "content")
                val sender = getObjectField(content, "sender") as? String ?: return@hook
                val recipient = getObjectField(content, "recipient") as? String ?: return@hook
                val body = getObjectField(content, "body") as? String ?: return@hook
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