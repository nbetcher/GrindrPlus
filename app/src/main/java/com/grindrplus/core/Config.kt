package com.grindrplus.core

import android.content.Context
import com.grindrplus.BuildConfig
import com.grindrplus.bridge.BridgeClient
import com.grindrplus.core.connections.ManagerLink
import com.grindrplus.manager.utils.AppCloneUtils
import org.json.JSONArray
import org.json.JSONObject

/** Where the settings in use came from. Only [LIVE] settings are ever sent back. */
enum class SettingsSource { LIVE, SAVED_COPY, DEFAULTS }

/**
 * Where [Config] loads settings from and saves them to. Ordinary changes travel as patches
 * (see [ConfigPatch]) so each side only ever changes the keys it changed; [replaceAll] is for
 * an explicit full replacement (Reset / Import in the manager).
 */
interface SettingsBackend {
    fun load(): Pair<JSONObject?, SettingsSource>
    fun savePatch(patch: JSONArray)
    fun replaceAll(json: JSONObject)

    /** `true` when [savePatch] keeps a change safe by itself until it can be delivered. */
    val keepsChanges: Boolean get() = false

    /** Changes kept that way, not delivered yet; they belong on top of whatever [load] gives. */
    fun pendingChanges(): JSONArray = JSONArray()
}

/**
 * Grindr side: live from the manager when connected, else the saved copy, else defaults. Changes
 * wait in the link's outbox, on disk, so they survive the manager being away and Grindr closing.
 * A change waiting there wins over one made to the same setting in the manager in the meantime.
 */
class ManagerSettingsBackend(private val link: ManagerLink) : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> {
        link.liveSettings()?.let { return it to SettingsSource.LIVE }
        link.settings()?.let { return it to SettingsSource.SAVED_COPY }
        return null to SettingsSource.DEFAULTS
    }

    override fun savePatch(patch: JSONArray) = link.sendSettingsPatch(patch)

    override val keepsChanges: Boolean get() = true

    override fun pendingChanges(): JSONArray = link.pendingSettings()

    override fun replaceAll(json: JSONObject) =
        link.sendSettingsPatch(JSONArray().put(ConfigPatch.set(emptyList(), json)))
}

/** Manager side: straight from the manager's own service. */
class BridgeSettingsBackend(private val client: BridgeClient) : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> {
        // null also when the manager's settings file can't be read: treated as "not loaded".
        val json = client.getConfig() ?: return null to SettingsSource.DEFAULTS
        return json to SettingsSource.LIVE
    }

    override fun savePatch(patch: JSONArray) = client.applyConfigPatch(patch)

    override fun replaceAll(json: JSONObject) = client.setConfig(json)
}

private object NoSettingsBackend : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> = null to SettingsSource.DEFAULTS
    override fun savePatch(patch: JSONArray) {}
    override fun replaceAll(json: JSONObject) {}
}

/**
 * Changes to the settings tree, as a JSON array of operations:
 * - `{"path": [...], "value": v}` stores `v` at the path (missing parents are created);
 * - `{"path": [...], "value": v, "ifAbsent": true}` only when nothing is stored there yet;
 * - `{"path": [...], "remove": true}` removes the path.
 *
 * An empty path means the whole tree (a set replaces everything). Operations apply in order.
 */
object ConfigPatch {
    fun set(path: List<String>, value: Any?, ifAbsent: Boolean = false): JSONObject =
        JSONObject()
            .put("path", JSONArray(path))
            .put("value", copyValue(value))
            .apply { if (ifAbsent) put("ifAbsent", true) }

    fun remove(path: List<String>): JSONObject =
        JSONObject().put("path", JSONArray(path)).put("remove", true)

    /** Applies [patch] to [target] in place. Malformed operations are skipped. */
    fun apply(target: JSONObject, patch: JSONArray) {
        for (i in 0 until patch.length()) {
            val op = patch.optJSONObject(i) ?: continue
            applyOp(target, op)
        }
    }

    /**
     * [older] followed by [newer], minus the older operations a newer one makes pointless
     * (same path or a parent of it, newest value wins). "If absent" operations never replace
     * anything, so they don't hide older ones.
     */
    fun merge(older: JSONArray, newer: JSONArray): JSONArray {
        val newerOps = newer.ops()
        val overriding = newerOps.filterNot { it.optBoolean("ifAbsent") }.mapNotNull { pathOf(it) }
        val result = JSONArray()
        for (op in older.ops()) {
            val path = pathOf(op) ?: continue
            if (overriding.none { isPrefix(it, path) }) result.put(op)
        }
        newerOps.forEach { result.put(it) }
        return result
    }

    private fun applyOp(target: JSONObject, op: JSONObject) {
        val path = pathOf(op) ?: return

        if (op.optBoolean("remove", false)) {
            if (path.isEmpty()) {
                clear(target)
                return
            }
            val parent = navigate(target, path.dropLast(1), create = false) ?: return
            parent.remove(path.last())
            return
        }

        if (!op.has("value")) return
        val value = copyValue(op.get("value"))
        val ifAbsent = op.optBoolean("ifAbsent", false)

        if (path.isEmpty()) {
            val replacement = value as? JSONObject ?: return
            if (ifAbsent && target.length() > 0) return
            clear(target)
            replacement.keys().forEach { key -> target.put(key, replacement.get(key)) }
            return
        }

        val parent = navigate(target, path.dropLast(1), create = true) ?: return
        if (ifAbsent && parent.has(path.last())) return
        parent.put(path.last(), value)
    }

    private fun navigate(root: JSONObject, path: List<String>, create: Boolean): JSONObject? {
        var current = root
        for (key in path) {
            current = current.optJSONObject(key)
                ?: if (create) JSONObject().also { current.put(key, it) } else return null
        }
        return current
    }

    private fun clear(json: JSONObject) {
        json.keys().asSequence().toList().forEach { json.remove(it) }
    }

    private fun pathOf(op: JSONObject): List<String>? {
        val array = op.optJSONArray("path") ?: return null
        return (0 until array.length()).map { array.optString(it) }
    }

    private fun isPrefix(prefix: List<String>, path: List<String>): Boolean =
        prefix.size <= path.size && prefix.indices.all { prefix[it] == path[it] }

    private fun JSONArray.ops(): List<JSONObject> =
        (0 until length()).mapNotNull { optJSONObject(it) }

    private fun copyValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is JSONObject -> JSONObject(value.toString())
        is JSONArray -> JSONArray(value.toString())
        else -> value
    }
}

object Config {
    private val lock = Any()
    private var localConfig: JSONObject = JSONObject()
    private var backend: SettingsBackend = NoSettingsBackend

    /**
     * Changes made while the settings weren't live, for a backend that doesn't keep them itself
     * (see [SettingsBackend.keepsChanges]). Once live settings load they are applied on top of
     * them and sent as one patch.
     */
    private var unsentChanges = JSONArray()

    /** Changes collected by [inOneSave]; null outside it. Lock held. */
    private var collected: JSONArray? = null

    @Volatile
    var source: SettingsSource = SettingsSource.DEFAULTS
        private set

    val isConfigLoaded: Boolean
        get() = source == SettingsSource.LIVE

    /** Whether the last change sent to the backend was taken. Changes kept until later don't count. */
    @Volatile
    var lastChangeSaved: Boolean = true
        private set

    /**
     * Hooks that were stored as on by default while they didn't do anything yet, with the text they
     * had then. An entry still holding that text was never the user's own choice.
     */
    private val OUTDATED_HOOK_TEXTS = mapOf(
        "Keep Alive WebSocket" to "Prevents WebSocket disconnections when app goes to background. Causes battery drain, use with caution."
    )

    private var currentPackageName = Constants.GRINDR_PACKAGE_NAME
    private val GLOBAL_SETTINGS = listOf(
        "first_launch", "analytics", "discreet_icon", "material_you", "debug_mode",
        "disable_permission_checks", "custom_manifest", "maps_api_key",
        "last_push_id", "last_news_fetch_ms", "news_fetch_interval_hours",
        "gplus_version_code",
        "spoofed_version_name", "spoofed_version_code",
        "auto_update_spoof", "last_spoof_fetch_ms", "calculator_first_launch",
        "keep_service_running"
    )

    private const val UPGRADE_MIGRATION_BELOW = 501

    fun initialize(packageName: String?, backend: SettingsBackend) = synchronized(lock) {
        if (packageName != null) {
            Logger.d("Initializing config for package: $packageName", LogSource.MANAGER)
        }

        this.backend = backend
        // Asked before loading: one delivered in between is then in the loaded settings already.
        val pending = pendingChanges(backend)
        val (loaded, loadedSource) = try {
            backend.load()
        } catch (e: Exception) {
            Logger.e("Failed to load config: ${e.message}", LogSource.MANAGER)
            null to SettingsSource.DEFAULTS
        }

        if (packageName != null) {
            currentPackageName = packageName
        }

        if (loaded != null && loadedSource != SettingsSource.DEFAULTS) {
            useSettings(loaded, loadedSource, pending)
        } else {
            useSettings(JSONObject(), SettingsSource.DEFAULTS, pending)
        }

        when (source) {
            SettingsSource.LIVE -> {}
            SettingsSource.SAVED_COPY ->
                Logger.w("Manager not connected yet. Using the saved copy of the settings; changes are sent once it connects.", LogSource.MANAGER)
            SettingsSource.DEFAULTS ->
                Logger.w("No settings available yet. Using defaults; changes are sent once the manager connects.", LogSource.MANAGER)
        }

        migrateOnUpgrade()
    }

    /**
     * Switches from the saved copy or defaults to the manager's live settings: changes made in
     * the meantime are applied on top and sent, then missing entries are re-added. Does nothing
     * when the settings in use are already live. Returns `true` when it switched; the caller then
     * re-checks hooks and tasks (outside any lock).
     */
    fun reloadFromManager(): Boolean {
        if (source == SettingsSource.LIVE) return false

        // The manager call happens before taking the lock: readers never wait on it.
        val pending = pendingChanges(backend)
        val (loaded, loadedSource) = try {
            backend.load()
        } catch (e: Exception) {
            Logger.e("Failed to reload config: ${e.message}", LogSource.MANAGER)
            return false
        }
        if (loaded == null || loadedSource != SettingsSource.LIVE) return false

        synchronized(lock) {
            if (source == SettingsSource.LIVE) return false
            useSettings(loaded, SettingsSource.LIVE, pending)
            Logger.i("Switched to live settings from the manager", LogSource.MANAGER)

            migrateOnUpgrade()
        }
        return true
    }

    private fun pendingChanges(backend: SettingsBackend): JSONArray = try {
        backend.pendingChanges()
    } catch (e: Exception) {
        Logger.e("Failed to read the changes not sent yet: ${e.message}", LogSource.MANAGER)
        JSONArray()
    }

    /**
     * Takes [loaded] as the settings in use, with the changes not yet delivered applied on top:
     * [pending] (taken before loading), then those made since. Lock held.
     */
    private fun useSettings(loaded: JSONObject, loadedSource: SettingsSource, pending: JSONArray) {
        // Before the changes go on top: they would create "clones", and the old settings would
        // then never be moved into it.
        val migration = moveToCloneFormat(loaded)

        ConfigPatch.apply(loaded, pending)
        ConfigPatch.apply(loaded, pendingChanges(backend))
        ConfigPatch.apply(loaded, unsentChanges)
        localConfig = loaded
        source = loadedSource

        // Only worth telling the manager when it is about its own settings, not a copy or defaults.
        if (loadedSource == SettingsSource.LIVE) {
            if (migration.length() > 0) sendPatch(migration)
            ensurePackageExists(currentPackageName)
        }

        if (loadedSource == SettingsSource.LIVE && unsentChanges.length() > 0) {
            val replay = unsentChanges
            unsentChanges = JSONArray()
            Logger.i("Sending ${replay.length()} setting change(s) made before the manager connected", LogSource.MANAGER)
            sendPatch(replay)
        }
    }

    /** Test hook: forgets changes that were never sent. */
    internal fun discardUnsentChanges() {
        synchronized(lock) { unsentChanges = JSONArray() }
    }

    private fun migrateOnUpgrade() = synchronized(lock) {
        if (!isConfigLoaded) return
        val stored = localConfig.optInt("gplus_version_code", 0)
        if (stored >= UPGRADE_MIGRATION_BELOW) return

        val clones = localConfig.optJSONObject("clones")
        if (clones != null) {
            val keys = clones.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val alwaysOnline = clones.optJSONObject(pkg)
                    ?.optJSONObject("tasks")
                    ?.optJSONObject("Always Online") ?: continue
                if (alwaysOnline.optBoolean("enabled", false)) {
                    alwaysOnline.put("enabled", false)
                    record(ConfigPatch.set(listOf("clones", pkg, "tasks", "Always Online", "enabled"), false))
                    Logger.i("Forced 'Always Online' off for $pkg (upgrade from versionCode $stored)", LogSource.MANAGER)
                }
            }
        }

        if (localConfig.optBoolean("analytics", false)) {
            localConfig.put("analytics", false)
            record(ConfigPatch.set(listOf("analytics"), false))
            Logger.i("Forced analytics off (upgrade from versionCode $stored)", LogSource.MANAGER)
        }

        localConfig.put("gplus_version_code", BuildConfig.VERSION_CODE)
        record(ConfigPatch.set(listOf("gplus_version_code"), BuildConfig.VERSION_CODE))
    }

    private fun isGlobalSetting(name: String): Boolean {
        return name in GLOBAL_SETTINGS
    }

    /**
     * Moves settings saved before clones were supported into `clones`, in place. Returns the same
     * change as a [ConfigPatch] (empty when [settings] already has `clones`).
     */
    internal fun moveToCloneFormat(settings: JSONObject): JSONArray {
        val change = JSONArray()
        if (settings.has("clones")) return change

        val cloneSettings = JSONObject()
        val keysToMove = mutableListOf<String>()

        if (settings.has("hooks")) {
            val defaultPackageConfig = JSONObject()
            defaultPackageConfig.put("hooks", settings.get("hooks"))
            cloneSettings.put(Constants.GRINDR_PACKAGE_NAME, defaultPackageConfig)

            val keys = settings.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key != "hooks" && !isGlobalSetting(key)) {
                    defaultPackageConfig.put(key, settings.get(key))
                    keysToMove.add(key)
                }
            }
            keysToMove.forEach { settings.remove(it) }
        } else {
            cloneSettings.put(Constants.GRINDR_PACKAGE_NAME, JSONObject().put("hooks", JSONObject()))
        }

        settings.put("clones", cloneSettings)
        change.put(ConfigPatch.set(listOf("clones"), cloneSettings, ifAbsent = true))
        keysToMove.forEach { change.put(ConfigPatch.remove(listOf(it))) }
        return change
    }

    fun setCurrentPackage(packageName: String) = synchronized(lock) {
        Logger.d("Setting current package to $packageName", LogSource.MANAGER)
        currentPackageName = packageName
        if (isConfigLoaded) {
            ensurePackageExists(packageName)
        }
    }

    fun getCurrentPackage(): String {
        return currentPackageName
    }

    private fun ensurePackageExists(packageName: String) = synchronized(lock) {
        Logger.d("Ensuring package $packageName exists in config", LogSource.MANAGER)
        val clones = localConfig.optJSONObject("clones") ?: JSONObject().also {
            localConfig.put("clones", it)
        }

        if (!clones.has(packageName)) {
            val entry = JSONObject().put("hooks", JSONObject())
            clones.put(packageName, entry)
            record(ConfigPatch.set(listOf("clones", packageName), entry, ifAbsent = true))
        }
    }

    fun getAvailablePackages(context: Context): List<String> {
        Logger.d("Getting available packages", LogSource.MANAGER)
        val installedClones = listOf(Constants.GRINDR_PACKAGE_NAME) + AppCloneUtils.getExistingClones(context)
        return synchronized(lock) {
            val clones = localConfig.optJSONObject("clones")
            if (clones == null) {
                listOf(Constants.GRINDR_PACKAGE_NAME)
            } else {
                installedClones.filter { pkg -> clones.has(pkg) }
            }
        }
    }

    fun readRemoteConfig(): JSONObject? {
        return try {
            backend.load().first
        } catch (e: Exception) {
            Logger.e("Failed to read config file: ${e.message}", LogSource.MANAGER)
            Logger.writeRaw(e.stackTraceToString())
            null
        }
    }

    /**
     * Replaces ALL stored settings with [json] (Reset / Import in the manager). Allowed even when
     * the settings in use aren't live, so a damaged settings file can be repaired. Ordinary
     * changes go through [put] and friends, which only send what changed. Returns `false` when it
     * couldn't be saved; the old settings then stay in use, here and in the file.
     */
    fun writeRemoteConfig(json: JSONObject): Boolean = synchronized(lock) {
        try {
            backend.replaceAll(json)
        } catch (e: Exception) {
            Logger.e("Failed to write config file: ${e.message}", LogSource.MANAGER)
            Logger.writeRaw(e.stackTraceToString())
            return false
        }
        unsentChanges = JSONArray()
        localConfig = JSONObject(json.toString())
        return true
    }

    /**
     * Records one change: sent straight away when the settings are live or the backend keeps it
     * safe, otherwise kept here until they are live (see [useSettings]).
     */
    private fun record(change: JSONObject) {
        synchronized(lock) {
            val patch = JSONArray().put(change)
            if (source == SettingsSource.LIVE || backend.keepsChanges) {
                sendPatch(patch)
            } else {
                Logger.d("Keeping a settings change until the settings are live (${source.name.lowercase()})", LogSource.MANAGER)
                unsentChanges = ConfigPatch.merge(unsentChanges, patch)
            }
        }
    }

    /**
     * Runs [block] and saves the changes made in it together. Every save in the manager waits for the
     * phone's storage, and its first start adds dozens of entries, on the main thread.
     */
    fun inOneSave(block: () -> Unit): Unit = synchronized(lock) {
        if (collected != null) return block()
        collected = JSONArray()
        try {
            block()
        } finally {
            val changes = collected
            collected = null
            if (changes != null && changes.length() > 0) sendPatch(changes)
        }
    }

    /** Lock held. */
    private fun sendPatch(patch: JSONArray) {
        collected?.let {
            collected = ConfigPatch.merge(it, patch)
            return
        }
        try {
            backend.savePatch(patch)
            lastChangeSaved = true
        } catch (e: Exception) {
            lastChangeSaved = false
            Logger.e("Failed to send settings change: ${e.message}", LogSource.MANAGER)
            Logger.writeRaw(e.stackTraceToString())
        }
    }

    private fun packagePath(vararg keys: String): List<String> =
        listOf("clones", currentPackageName) + keys

    private fun settingPath(name: String): List<String> =
        if (isGlobalSetting(name)) listOf(name) else packagePath(name)

    fun getCurrentPackageConfig(): JSONObject = synchronized(lock) {
        val clones = localConfig.optJSONObject("clones")
            ?: JSONObject().also { localConfig.put("clones", it) }

        return clones.optJSONObject(currentPackageName)
            ?: JSONObject().also { clones.put(currentPackageName, it) }
    }

    fun put(name: String, value: Any) = putSetting(name, value, ifAbsent = false)

    private fun putSetting(name: String, value: Any, ifAbsent: Boolean) = synchronized(lock) {
        Logger.d("Setting $name changed", LogSource.MANAGER)
        if (isGlobalSetting(name)) {
            localConfig.put(name, value)
        } else {
            val packageConfig = getCurrentPackageConfig()
            packageConfig.put(name, value)
        }

        record(ConfigPatch.set(settingPath(name), value, ifAbsent))
    }

    /**
     * The stored value, always in the same kind as [default] (yes/no, text or number), or [default]
     * when nothing usable is stored. A hand-edited or old file can hold the wrong kind.
     */
    fun get(name: String, default: Any, autoPut: Boolean = false): Any = synchronized(lock) {
        val rawValue = if (isGlobalSetting(name)) {
            localConfig.opt(name)
        } else {
            val packageConfig = getCurrentPackageConfig()
            packageConfig.opt(name)
        }

        if (rawValue == null) {
            // "If absent": a default filled in here must never overwrite a value stored elsewhere.
            if (autoPut) putSetting(name, default, ifAbsent = true)
            return default
        }

        return inKindOf(default, rawValue)
    }

    /** Like [get], for another installed Grindr. Only reads: a package without settings gets no entry. */
    fun getForPackage(packageName: String, name: String, default: Any): Any = synchronized(lock) {
        val holder = if (isGlobalSetting(name)) {
            localConfig
        } else {
            localConfig.optJSONObject("clones")?.optJSONObject(packageName)
        }
        return inKindOf(default, holder?.opt(name) ?: return default)
    }

    private fun inKindOf(default: Any, rawValue: Any): Any {
        if (rawValue == JSONObject.NULL) return default

        return when (default) {
            is Boolean -> when {
                rawValue is Boolean -> rawValue
                rawValue is String && rawValue.equals("true", ignoreCase = true) -> true
                rawValue is String && rawValue.equals("false", ignoreCase = true) -> false
                else -> default
            }
            is String -> when (rawValue) {
                is String -> rawValue
                is Number, is Boolean -> rawValue.toString()
                else -> default
            }
            is Number -> {
                if (rawValue is String) {
                    try {
                        rawValue.toInt()
                    } catch (_: NumberFormatException) {
                        try {
                            rawValue.toDouble()
                        } catch (_: NumberFormatException) {
                            default
                        }
                    }
                } else {
                    rawValue as? Number ?: default
                }
            }
            else -> rawValue
        }
    }

    fun setHookEnabled(hookName: String, enabled: Boolean) = synchronized(lock) {
        Logger.d("Setting hook $hookName to $enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks")
            ?: JSONObject().also { packageConfig.put("hooks", it) }

        val hook = hooks.optJSONObject(hookName) ?: return
        hook.put("enabled", enabled)
        record(ConfigPatch.set(packagePath("hooks", hookName, "enabled"), enabled))
    }

    fun isHookEnabled(hookName: String): Boolean = synchronized(lock) {
        Logger.d("Checking if hook $hookName is enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks") ?: return false
        return hooks.optJSONObject(hookName)?.optBoolean("enabled", false) == true
    }

    fun setTaskEnabled(taskId: String, enabled: Boolean) = synchronized(lock) {
        Logger.d("Setting task $taskId to $enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks")
            ?: JSONObject().also { packageConfig.put("tasks", it) }

        val task = tasks.optJSONObject(taskId) ?: return
        task.put("enabled", enabled)
        record(ConfigPatch.set(packagePath("tasks", taskId, "enabled"), enabled))
    }

    fun isTaskEnabled(
        taskId: String,
        packageName: String = getCurrentPackage()
    ): Boolean = synchronized(lock) {
        Logger.d("Checking if task $taskId is enabled", LogSource.MANAGER)
        val tasks = localConfig.optJSONObject("clones")?.optJSONObject(packageName)
            ?.optJSONObject("tasks") ?: return false
        return tasks.optJSONObject(taskId)?.optBoolean("enabled", false) == true
    }

    fun getTasksSettings(): Map<String, Pair<String, Boolean>> = synchronized(lock) {
        Logger.d("Getting tasks settings", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks") ?: return emptyMap()
        val map = mutableMapOf<String, Pair<String, Boolean>>()

        val keys = tasks.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = tasks.optJSONObject(key) ?: continue
            map[key] = Pair(obj.optString("description", ""), obj.optBoolean("enabled", false))
        }

        return map
    }

    fun initTaskSettings(taskId: String, description: String, state: Boolean) = synchronized(lock) {
        Logger.d("Initializing task settings for $taskId", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks")
            ?: JSONObject().also { packageConfig.put("tasks", it) }

        val existing = tasks.optJSONObject(taskId)
        if (existing != null) {
            refreshEntry(existing, packagePath("tasks", taskId), description, state)
        } else {
            val entry = JSONObject().apply {
                put("description", description)
                put("enabled", state)
            }
            tasks.put(taskId, entry)
            record(ConfigPatch.set(packagePath("tasks", taskId), entry, ifAbsent = true))
        }
    }

    /**
     * Brings an existing entry up to date: today's text, and an on/off value when it has none (a
     * trimmed or hand-edited file, or a switch saved before its entry). A text is only saved when
     * the settings are live: a change made on an old saved copy would wait to overwrite newer ones.
     */
    private fun refreshEntry(entry: JSONObject, path: List<String>, description: String, state: Boolean) {
        if (!entry.has("description") || entry.optString("description") != description) {
            entry.put("description", description)
            if (isConfigLoaded) record(ConfigPatch.set(path + "description", description))
        }
        if (!entry.has("enabled")) {
            entry.put("enabled", state)
            record(ConfigPatch.set(path + "enabled", state, ifAbsent = true))
        }
    }

    fun initHookSettings(name: String, description: String, state: Boolean) = synchronized(lock) {
        Logger.d("Initializing hook settings for $name", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks")
            ?: JSONObject().also { packageConfig.put("hooks", it) }

        val existing = hooks.optJSONObject(name)
        if (existing != null) {
            if (existing.optString("description") == OUTDATED_HOOK_TEXTS[name]) {
                existing.put("description", description)
                existing.put("enabled", state)
                if (isConfigLoaded) record(ConfigPatch.set(packagePath("hooks", name), existing))
            } else {
                refreshEntry(existing, packagePath("hooks", name), description, state)
            }
        } else {
            val entry = JSONObject().apply {
                put("description", description)
                put("enabled", state)
            }
            hooks.put(name, entry)
            record(ConfigPatch.set(packagePath("hooks", name), entry, ifAbsent = true))
        }
    }

    fun getHooksSettings(): Map<String, Pair<String, Boolean>> = synchronized(lock) {
        Logger.d("Getting hooks settings", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks") ?: return emptyMap()
        val map = mutableMapOf<String, Pair<String, Boolean>>()

        val keys = hooks.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = hooks.optJSONObject(key) ?: continue
            map[key] = Pair(obj.optString("description", ""), obj.optBoolean("enabled", false))
        }

        return map
    }
}
