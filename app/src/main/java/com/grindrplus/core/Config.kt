package com.grindrplus.core

import android.content.Context
import com.grindrplus.BuildConfig
import com.grindrplus.GrindrPlus
import com.grindrplus.bridge.BridgeClient
import com.grindrplus.core.connections.ManagerLink
import com.grindrplus.manager.utils.AppCloneUtils
import org.json.JSONObject

/** Where the settings in use came from. Only [LIVE] settings are ever sent back. */
enum class SettingsSource { LIVE, SAVED_COPY, DEFAULTS }

/** Where [Config] loads settings from and saves them to. */
interface SettingsBackend {
    fun load(): Pair<JSONObject?, SettingsSource>
    fun save(json: JSONObject)
}

/** Grindr side: live from the manager when connected, else the saved copy, else defaults. */
class ManagerSettingsBackend(private val link: ManagerLink) : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> {
        link.liveSettings()?.let { return it to SettingsSource.LIVE }
        link.settings()?.let { return it to SettingsSource.SAVED_COPY }
        return null to SettingsSource.DEFAULTS
    }

    override fun save(json: JSONObject) = link.saveSettings(json)
}

/** Manager side: straight from the manager's own service. */
class BridgeSettingsBackend(private val client: BridgeClient) : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> {
        val json = client.getConfig() ?: return null to SettingsSource.DEFAULTS
        return json to SettingsSource.LIVE
    }

    override fun save(json: JSONObject) = client.setConfig(json)
}

private object NoSettingsBackend : SettingsBackend {
    override fun load(): Pair<JSONObject?, SettingsSource> = null to SettingsSource.DEFAULTS
    override fun save(json: JSONObject) {}
}

object Config {
    private val lock = Any()
    private var localConfig: JSONObject = JSONObject()
    private var backend: SettingsBackend = NoSettingsBackend

    @Volatile
    var source: SettingsSource = SettingsSource.DEFAULTS
        private set

    val isConfigLoaded: Boolean
        get() = source == SettingsSource.LIVE

    private var currentPackageName = Constants.GRINDR_PACKAGE_NAME
    private val GLOBAL_SETTINGS = listOf(
        "first_launch", "analytics", "discreet_icon", "material_you", "debug_mode",
        "disable_permission_checks", "custom_manifest", "maps_api_key",
        "last_push_id", "last_news_fetch_ms", "news_fetch_interval_hours",
        "gplus_version_code",
        "spoofed_version_name", "spoofed_version_code",
        "auto_update_spoof", "last_spoof_fetch_ms"
    )

    private const val UPGRADE_MIGRATION_BELOW = 501

    fun initialize(packageName: String?, backend: SettingsBackend) = synchronized(lock) {
        if (packageName != null) {
            Logger.d("Initializing config for package: $packageName", LogSource.MANAGER)
        }

        this.backend = backend
        val (loaded, loadedSource) = try {
            backend.load()
        } catch (e: Exception) {
            Logger.e("Failed to load config: ${e.message}", LogSource.MANAGER)
            null to SettingsSource.DEFAULTS
        }

        if (loaded != null && loadedSource != SettingsSource.DEFAULTS) {
            localConfig = loaded
            source = loadedSource
        } else {
            localConfig = JSONObject()
            source = SettingsSource.DEFAULTS
        }

        when (source) {
            SettingsSource.LIVE -> {}
            SettingsSource.SAVED_COPY ->
                Logger.w("Manager not connected yet. Using the saved copy of the settings; changes stay local until it connects.", LogSource.MANAGER)
            SettingsSource.DEFAULTS ->
                Logger.w("No settings available yet. Using defaults; changes stay local until the manager connects.", LogSource.MANAGER)
        }

        if (packageName != null) {
            currentPackageName = packageName
        }

        migrateToMultiCloneFormat()
        migrateOnUpgrade()
    }

    /**
     * Switches from the saved copy or defaults to the manager's live settings, then re-adds any
     * missing hook entries. Does nothing when the settings in use are already live: those may
     * hold changes still on their way to the manager.
     */
    fun reloadFromManager() {
        synchronized(lock) {
            if (source == SettingsSource.LIVE) return

            val (loaded, loadedSource) = try {
                backend.load()
            } catch (e: Exception) {
                Logger.e("Failed to reload config: ${e.message}", LogSource.MANAGER)
                return
            }
            if (loaded == null || loadedSource != SettingsSource.LIVE) return

            localConfig = loaded
            source = SettingsSource.LIVE
            Logger.i("Switched to live settings from the manager", LogSource.MANAGER)

            migrateToMultiCloneFormat()
            migrateOnUpgrade()
        }

        // Outside the lock: registerHooks waits on another thread that also needs it.
        GrindrPlus.hookManager.registerHooks(init = false)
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
                    Logger.i("Forced 'Always Online' off for $pkg (upgrade from versionCode $stored)", LogSource.MANAGER)
                }
            }
        }

        if (localConfig.optBoolean("analytics", false)) {
            localConfig.put("analytics", false)
            Logger.i("Forced analytics off (upgrade from versionCode $stored)", LogSource.MANAGER)
        }

        localConfig.put("gplus_version_code", BuildConfig.VERSION_CODE)
        writeRemoteConfig(localConfig)
    }

    private fun isGlobalSetting(name: String): Boolean {
        return name in GLOBAL_SETTINGS
    }

    private fun migrateToMultiCloneFormat() = synchronized(lock) {
        if (!localConfig.has("clones")) {
            Logger.d("Migrating to multi-clone format", LogSource.MANAGER)
            val cloneSettings = JSONObject()

            if (localConfig.has("hooks")) {
                val defaultPackageConfig = JSONObject()
                defaultPackageConfig.put("hooks", localConfig.get("hooks"))
                cloneSettings.put(Constants.GRINDR_PACKAGE_NAME, defaultPackageConfig)

                val keysToMove = mutableListOf<String>()
                val keys = localConfig.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key != "hooks" && !isGlobalSetting(key)) {
                        defaultPackageConfig.put(key, localConfig.get(key))
                        keysToMove.add(key)
                    }
                }
                keysToMove.forEach { localConfig.remove(it) }
            } else {
                cloneSettings.put(Constants.GRINDR_PACKAGE_NAME, JSONObject().put("hooks", JSONObject()))
            }

            localConfig.put("clones", cloneSettings)
            writeRemoteConfig(localConfig)
        }

        if (isConfigLoaded) {
            ensurePackageExists(currentPackageName)
        }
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
            clones.put(packageName, JSONObject().put("hooks", JSONObject()))
            writeRemoteConfig(localConfig)
        }
    }

    fun getAvailablePackages(context: Context): List<String> {
        Logger.d("Getting available packages", LogSource.MANAGER)
        val installedClones = listOf(Constants.GRINDR_PACKAGE_NAME) + AppCloneUtils.getExistingClones(context)
        val clones = localConfig.optJSONObject("clones") ?: return listOf(Constants.GRINDR_PACKAGE_NAME)

        return installedClones.filter { pkg ->
            clones.has(pkg)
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

    fun writeRemoteConfig(json: JSONObject) = synchronized(lock) {
        if (source != SettingsSource.LIVE) {
            Logger.d("Not sending settings: they aren't live (${source.name.lowercase()})", LogSource.MANAGER)
            return
        }
        try {
            backend.save(json)
        } catch (e: Exception) {
            Logger.e("Failed to write config file: ${e.message}", LogSource.MANAGER)
            Logger.writeRaw(e.stackTraceToString())
        }
    }

    fun getCurrentPackageConfig(): JSONObject = synchronized(lock) {
        val clones = localConfig.optJSONObject("clones")
            ?: JSONObject().also { localConfig.put("clones", it) }

        return clones.optJSONObject(currentPackageName)
            ?: JSONObject().also { clones.put(currentPackageName, it) }
    }

    fun put(name: String, value: Any) = synchronized(lock) {
        Logger.d("Setting $name to $value", LogSource.MANAGER)
        if (isGlobalSetting(name)) {
            localConfig.put(name, value)
        } else {
            val packageConfig = getCurrentPackageConfig()
            packageConfig.put(name, value)
        }

        writeRemoteConfig(localConfig)
    }

    fun get(name: String, default: Any, autoPut: Boolean = false): Any = synchronized(lock) {
        val rawValue = if (isGlobalSetting(name)) {
            localConfig.opt(name)
        } else {
            val packageConfig = getCurrentPackageConfig()
            packageConfig.opt(name)
        }

        if (rawValue == null) {
            if (autoPut) put(name, default)
            return default
        }

        return when (default) {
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

        hooks.optJSONObject(hookName)?.put("enabled", enabled)
        writeRemoteConfig(localConfig)
    }

    fun isHookEnabled(hookName: String): Boolean = synchronized(lock) {
        Logger.d("Checking if hook $hookName is enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks") ?: return false
        return hooks.optJSONObject(hookName)?.getBoolean("enabled") == true
    }

    fun setTaskEnabled(taskId: String, enabled: Boolean) = synchronized(lock) {
        Logger.d("Setting task $taskId to $enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks")
            ?: JSONObject().also { packageConfig.put("tasks", it) }

        tasks.optJSONObject(taskId)?.put("enabled", enabled)
        writeRemoteConfig(localConfig)
    }

    fun isTaskEnabled(taskId: String): Boolean = synchronized(lock) {
        Logger.d("Checking if task $taskId is enabled", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks") ?: return false
        return tasks.optJSONObject(taskId)?.getBoolean("enabled") == true
    }

    fun getTasksSettings(): Map<String, Pair<String, Boolean>> = synchronized(lock) {
        Logger.d("Getting tasks settings", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks") ?: return emptyMap()
        val map = mutableMapOf<String, Pair<String, Boolean>>()

        val keys = tasks.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val obj = tasks.getJSONObject(key)
            map[key] = Pair(obj.getString("description"), obj.getBoolean("enabled"))
        }

        return map
    }

    fun initTaskSettings(taskId: String, description: String, state: Boolean) = synchronized(lock) {
        Logger.d("Initializing task settings for $taskId", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val tasks = packageConfig.optJSONObject("tasks")
            ?: JSONObject().also { packageConfig.put("tasks", it) }

        if (tasks.optJSONObject(taskId) == null) {
            tasks.put(taskId, JSONObject().apply {
                put("description", description)
                put("enabled", state)
            })

            writeRemoteConfig(localConfig)
        }
    }

    fun initHookSettings(name: String, description: String, state: Boolean) = synchronized(lock) {
        Logger.d("Initializing hook settings for $name", LogSource.MANAGER)
        val packageConfig = getCurrentPackageConfig()
        val hooks = packageConfig.optJSONObject("hooks")
            ?: JSONObject().also { packageConfig.put("hooks", it) }

        if (hooks.optJSONObject(name) == null) {
            hooks.put(name, JSONObject().apply {
                put("description", description)
                put("enabled", state)
            })

            writeRemoteConfig(localConfig)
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
            val obj = hooks.getJSONObject(key)
            map[key] = Pair(obj.getString("description"), obj.getBoolean("enabled"))
        }

        return map
    }
}