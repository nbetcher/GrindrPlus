package com.grindrplus.core

import android.annotation.SuppressLint
import android.content.Context
import com.grindrplus.BuildConfig
import com.grindrplus.bridge.BridgeClient
import com.grindrplus.core.connections.ManagerLink
import com.grindrplus.core.connections.OutboxMessage
import com.grindrplus.utils.Hook
import com.grindrplus.utils.Task
import timber.log.Timber
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LogLevel { DEBUG, INFO, WARNING, ERROR, SUCCESS }
enum class LogSource { MODULE, MANAGER, HOOK, TASK, BRIDGE, UNKNOWN, HTTP }

@SuppressLint("StaticFieldLeak", "ConstantLocale")
object Logger {
    private const val TAG = "GrindrPlus"
    private var isModuleContext = false
    @Volatile private var bridgeClient: BridgeClient? = null
    @Volatile private var managerLink: ManagerLink? = null
    private val hookPrefixes = ConcurrentHashMap<String, String>()
    // DateTimeFormatter is thread-safe (SimpleDateFormat is not, and every thread logs).
    private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    /** Longest raw log text sent to the manager; longer text is cut and marked. */
    internal const val MAX_RAW_LOG_CHARS = 64 * 1024

    /** Manager process: logs go straight to the manager's own service. */
    fun initialize(context: Context, bridge: BridgeClient, isModule: Boolean) {
        bridgeClient = bridge
        isModuleContext = isModule

        if (Timber.forest().isEmpty()) {
            Timber.plant(Timber.DebugTree())
        }
    }

    /** Grindr process: logs are queued on the manager link and never wait for the manager. */
    fun initialize(context: Context, link: ManagerLink) {
        managerLink = link
        isModuleContext = true

        if (Timber.forest().isEmpty()) {
            Timber.plant(Timber.DebugTree())
        }
    }

    fun registerHookPrefix(subName: String, prefix: String = subName) {
        hookPrefixes[subName] = prefix
    }

    fun unregisterHookPrefix(subName: String) {
        hookPrefixes.remove(subName)
    }

    fun d(message: String, source: LogSource? = null, subName: String? = null) {
        if (!debugEnabled) return
        log(message, LogLevel.DEBUG, source ?: getDefaultSource(), subName)
    }

    fun i(message: String, source: LogSource? = null, subName: String? = null) =
        log(message, LogLevel.INFO, source ?: getDefaultSource(), subName)

    fun w(message: String, source: LogSource? = null, subName: String? = null) =
        log(message, LogLevel.WARNING, source ?: getDefaultSource(), subName)

    fun e(message: String, source: LogSource? = null, subName: String? = null) =
        log(message, LogLevel.ERROR, source ?: getDefaultSource(), subName)

    fun s(message: String, source: LogSource? = null, subName: String? = null) =
        log(message, LogLevel.SUCCESS, source ?: getDefaultSource(), subName)

    fun log(
        text: String,
        level: LogLevel = LogLevel.INFO,
        source: LogSource = LogSource.UNKNOWN,
        subName: String? = null
    ) {
        val message = hideJsonText(text)
        val conciseMessage = fileLine(message, level, source, subName)

        val logcatMessage = buildLogcatMessage(source, subName, message, level == LogLevel.SUCCESS)
        when (level) {
            LogLevel.DEBUG -> Timber.tag(TAG).v(logcatMessage)
            LogLevel.INFO -> Timber.tag(TAG).i(logcatMessage)
            LogLevel.WARNING -> Timber.tag(TAG).w(logcatMessage)
            LogLevel.ERROR -> Timber.tag(TAG).e(logcatMessage)
            LogLevel.SUCCESS -> Timber.tag(TAG).i(logcatMessage)
        }

        sendRaw(conciseMessage)
    }

    /** [message] as a line of the log file, in the form the manager's log screen reads. */
    internal fun fileLine(
        message: String,
        level: LogLevel,
        source: LogSource,
        subName: String? = null
    ): String {
        val priorityChar = when(level) {
            LogLevel.DEBUG -> "V"
            LogLevel.INFO -> "I"
            LogLevel.WARNING -> "W"
            LogLevel.ERROR -> "E"
            LogLevel.SUCCESS -> "S"
        }

        val timestamp = LocalDateTime.now().format(dateFormat)
        val sourceName = source.toString().lowercase()
        return if (subName != null) {
            "$priorityChar/$timestamp/$sourceName/$subName: $message"
        } else {
            "$priorityChar/$timestamp/$sourceName: $message"
        }
    }

    private fun buildLogcatMessage(source: LogSource, subName: String?, message: String, isSuccess: Boolean): String {
        val sourceStr = source.toString().lowercase().replaceFirstChar { it.uppercase() }

        val prefix = when {
            subName != null -> "$sourceStr: ${hookPrefixes[subName] ?: subName}"
            else -> sourceStr
        }

        return "$prefix: $message"
    }

    fun writeRaw(content: String) = sendRaw(hideJsonText(content))

    // Log lines keep the "P/timestamp/source: message" form the manager's log screen reads,
    // so they travel as raw lines.
    private fun sendRaw(rawContent: String) {
        val content = capRawLog(rawContent)
        managerLink?.let { link ->
            try {
                link.send(OutboxMessage.RawLog(content))
            } catch (e: Exception) {
                Timber.tag(TAG).e("Failed to queue log for the manager: ${e.message}")
            }
            return
        }

        bridgeClient?.let { bridge ->
            try {
                bridge.getService()?.writeRawLog(content)
            } catch (e: Exception) {
                Timber.tag(TAG).e("Failed to send log to bridge service: ${e.message}")
            }
        }
    }

    fun clearLogs() {
        bridgeClient?.let { bridge ->
            try {
                bridge.getService()?.clearLogs()
            } catch (e: Exception) {
                Timber.tag(TAG).e("Failed to clear logs in bridge service: ${e.message}")
            }
        }
    }

    // Android's JSON errors repeat their whole input: "<reason> at character N of <everything>" and
    // "Value <everything> of type X cannot be converted to Y". Stack trace lines after it are kept.
    private val jsonTextAfterPosition = Regex("( at character \\d+ of )[\\s\\S]*?(?=\\n\\tat |\\z)")
    private val jsonTextOfWrongType =
        Regex("Value [\\s\\S]*?( (?:at \\S+ )?of type \\S+ cannot be converted to )")

    /**
     * Leaves the input out of Android's JSON error texts. A damaged settings file or server answer
     * would otherwise land in the log as a whole, with keys, places and other people's profiles.
     */
    internal fun hideJsonText(text: String): String {
        var result = text
        if (" at character " in result) result = jsonTextAfterPosition.replace(result, "$1(text left out)")
        if (" cannot be converted to " in result) {
            result = jsonTextOfWrongType.replace(result, "Value (left out)$1")
        }
        return result
    }

    /** Cuts [content] to [MAX_RAW_LOG_CHARS], saying how much was left out. */
    internal fun capRawLog(content: String): String {
        if (content.length <= MAX_RAW_LOG_CHARS) return content
        val dropped = content.length - MAX_RAW_LOG_CHARS
        return content.take(MAX_RAW_LOG_CHARS) + "\n[truncated: $dropped more characters not logged]"
    }

    private fun getDefaultSource(): LogSource =
        if (isModuleContext) LogSource.MODULE else LogSource.MANAGER

    private val debugEnabled: Boolean
        get() = when (val value = Config.get("debug_mode", false)) {
            is Boolean -> value // We account for both strings and booleans
            is String -> value.equals("true", ignoreCase = true)
            else -> false
        } || BuildConfig.DEBUG // Always true in debug builds
}

fun Hook.logd(message: String) = Logger.d(message, LogSource.HOOK, this.hookName)
fun Hook.logi(message: String) = Logger.i(message, LogSource.HOOK, this.hookName)
fun Hook.logw(message: String) = Logger.w(message, LogSource.HOOK, this.hookName)
fun Hook.loge(message: String) = Logger.e(message, LogSource.HOOK, this.hookName)
fun Hook.logs(message: String) = Logger.s(message, LogSource.HOOK, this.hookName)

fun Task.logd(message: String) = Logger.d(message, LogSource.TASK, this.id)
fun Task.logi(message: String) = Logger.i(message, LogSource.TASK, this.id)
fun Task.logw(message: String) = Logger.w(message, LogSource.TASK, this.id)
fun Task.loge(message: String) = Logger.e(message, LogSource.TASK, this.id)
fun Task.logs(message: String) = Logger.s(message, LogSource.TASK, this.id)