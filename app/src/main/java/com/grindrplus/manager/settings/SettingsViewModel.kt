package com.grindrplus.manager.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.grindrplus.GrindrPlus
import com.grindrplus.bridge.ServiceKeeper
import com.grindrplus.bridge.ServiceRules
import com.grindrplus.hooks.FeatureGranting
import com.grindrplus.hooks.WebSocketAlive
import com.grindrplus.core.BridgeSettingsBackend
import com.grindrplus.core.Config
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.FeatureDefinitions
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.core.SettingsSource
import com.grindrplus.manager.fetchRemoteSpoof
import com.grindrplus.manager.server.ServerClient
import com.grindrplus.manager.server.ServerException
import com.grindrplus.manager.server.ServerSettings
import com.grindrplus.manager.settings.SettingsUtils.testMapsApiKey
import com.grindrplus.manager.ui.HttpClient
import com.grindrplus.manager.ui.isInstallOrCloneRunning
import com.grindrplus.manager.utils.AppCloneUtils
import com.grindrplus.manager.utils.AppIconManager
import com.grindrplus.manager.utils.FileOperationHandler
import com.grindrplus.utils.HookManager
import com.grindrplus.utils.TaskManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@SuppressLint("StaticFieldLeak")
class SettingsViewModel(
    private val context: Context,
) : ViewModel() {
    private val hookHideList = setOf(
        "Status Dialog",
        FeatureGranting.NAME,
    )

    private val _settingGroups = MutableStateFlow<List<SettingGroup>>(emptyList())
    val settingGroups: StateFlow<List<SettingGroup>> = _settingGroups

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _showApiKeyTestDialog = MutableStateFlow(false)
    val showApiKeyTestDialog: StateFlow<Boolean> = _showApiKeyTestDialog

    private val _apiKeyTestTitle = MutableStateFlow("")
    val apiKeyTestTitle: StateFlow<String> = _apiKeyTestTitle

    private val _apiKeyTestMessage = MutableStateFlow("")
    val apiKeyTestMessage: StateFlow<String> = _apiKeyTestMessage

    private val _apiKeyTestRawResponse = MutableStateFlow("")
    val apiKeyTestRawResponse: StateFlow<String> = _apiKeyTestRawResponse

    private val _apiKeyTestLoading = MutableStateFlow(false)
    val apiKeyTestLoading: StateFlow<Boolean> = _apiKeyTestLoading

    /** Text for the message bar; the screen calls [messageShown] once it was shown. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    fun messageShown(text: String) {
        _message.compareAndSet(text, null)
    }

    /** The Grindr apps on this phone that have settings, and the one these settings are for. */
    private val _availablePackages = MutableStateFlow<List<String>>(emptyList())
    val availablePackages: StateFlow<List<String>> = _availablePackages

    private val _currentPackage = MutableStateFlow(Config.getCurrentPackage())
    val currentPackage: StateFlow<String> = _currentPackage

    /** Set when a switch already said itself that it couldn't be changed. */
    private var changeRefused = false

    fun dismissApiKeyTestDialog() {
        _showApiKeyTestDialog.value = false
    }

    private fun showApiKeyTestDialog(
        isLoading: Boolean,
        title: String,
        message: String,
        rawResponse: String
    ) {
        _apiKeyTestLoading.value = isLoading
        _apiKeyTestTitle.value = title
        _apiKeyTestMessage.value = message
        _apiKeyTestRawResponse.value = rawResponse
        _showApiKeyTestDialog.value = true
    }

    private var isInitialLoad = true

    // Kept in the manager's own private storage, never in Config (the patched Grindr can read Config).
    private val serverSettings = ServerSettings(context)

    private fun grindrServerSettings(): List<Setting> = listOf(
        TextSetting(
            id = "grindr_server_address",
            title = "Address",
            description = "Where to download Grindr from. Leave empty for the usual one.",
            value = serverSettings.baseUrl,
            onValueChange = {
                try {
                    serverSettings.baseUrl = it
                } catch (e: IllegalArgumentException) {
                    Toast.makeText(context, ServerSettings.ADDRESS_RULE, Toast.LENGTH_SHORT).show()
                }
            },
            validator = { input ->
                val trimmed = input.trim()
                if (trimmed.isEmpty() || ServerSettings.isHttpsAddress(trimmed)) null else ServerSettings.ADDRESS_RULE
            }
        ),
        ButtonSetting(
            id = "grindr_server_test",
            title = "Test connection",
            buttonLabel = "Test",
            onClick = {
                viewModelScope.launch {
                    Toast.makeText(context, "Testing connection…", Toast.LENGTH_SHORT).show()
                    // listVersions only returns once the list's signature checked out.
                    val message = try {
                        val count = ServerClient(serverSettings, HttpClient.instance).listVersions().size
                        "Connected. The version list is genuine: $count versions"
                    } catch (e: ServerException) {
                        e.message ?: "Could not reach the server"
                    } catch (e: Exception) {
                        "Could not reach the server"
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
        ),
    )

    init {
        loadSettings()
    }

    /** Shows the settings of another Grindr app. */
    fun selectPackage(packageName: String) {
        Config.setCurrentPackage(packageName)
        _currentPackage.value = packageName
        loadSettings()
    }

    /** Tells the user what became of a change in the group [groupId]. */
    fun settingChanged(groupId: String) {
        if (changeRefused) {
            changeRefused = false
            return
        }
        // Server settings live on the phone and are always saved straight away.
        if (groupId == SERVER_GROUP_ID) {
            _message.value = "Setting updated"
            return
        }
        val saved = Config.lastChangeSaved
        _message.value = settingChangedMessage(Config.source, saved, usedByGrindr = groupId != MANAGER_GROUP_ID)
        // Show again what is really stored.
        if (!saved && Config.source == SettingsSource.LIVE) loadSettings()
    }

    fun exportSettings() {
        viewModelScope.launch {
            val settings = withContext(Dispatchers.IO) { Config.readRemoteConfig() }
            if (settings == null || settings.length() == 0) {
                _message.value = "Nothing to export: settings couldn't be read"
                return@launch
            }
            // Report only once a file was chosen and written.
            FileOperationHandler.exportFile("grindrplus_settings.json", settings.toString(4)) { written ->
                _message.value = if (written) "Settings exported" else "Settings not exported"
            }
        }
    }

    /** Replaces all settings with the picked [file], if it really holds our settings. */
    fun importSettings(file: Result<String>) {
        // Android closed this page behind the file picker: nothing started here would run.
        if (!viewModelScope.isActive) {
            Toast.makeText(context, "Not imported. Please try again.", Toast.LENGTH_LONG).show()
            return
        }
        viewModelScope.launch {
            val problem = withContext(Dispatchers.IO) { storeImport(file) }
            if (problem != null) {
                _message.value = problem
                return@launch
            }

            // Reads them back, brings older files up to date and adds what the file doesn't have.
            loadSettings().join()
            _message.value = "Settings imported"

            // Last: turning the disguise on closes this screen.
            if (Config.source == SettingsSource.LIVE) {
                AppIconManager(context).matchSetting(Config.get("discreet_icon", false) as Boolean)
            }
        }
    }

    /** Stores the settings in [file]; returns what to tell the user when that didn't work. */
    private fun storeImport(file: Result<String>): String? {
        val text = file.getOrNull() ?: return "Not imported: this file can't be read"
        return when (val check = checkImportedSettings(text)) {
            is ImportCheck.Refused -> check.message
            is ImportCheck.Ok ->
                if (Config.writeRemoteConfig(check.settings)) null
                else "Not imported: couldn't save. Your old settings are still in use"
        }
    }

    /** Puts all settings back to their defaults and restarts the manager. */
    fun resetSettings() {
        if (isInstallOrCloneRunning()) {
            _message.value = "An install is running. Try again when it's done"
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                Config.writeRemoteConfig(JSONObject()).also { if (it) serverSettings.resetAddress() }
            }
            if (!saved) {
                _message.value = "Not reset: couldn't save. Your settings are unchanged"
                return@launch
            }

            // Before the restart, so it uses the right launcher entry.
            AppIconManager(context).matchSetting(false)
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
                context.startActivity(
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            }
            Process.killProcess(Process.myPid())
        }
    }

    private fun setCamouflage(enabled: Boolean) {
        // Without loaded settings the choice can't be stored, so the icon must not change either.
        if (Config.source != SettingsSource.LIVE) {
            loadSettings()
            return
        }
        if (!AppIconManager(context).matchSetting(enabled)) {
            changeRefused = true
            _message.value = "Couldn't change the app icon"
            loadSettings()
            return
        }
        Config.put("discreet_icon", enabled)
    }

    fun loadSettings(): Job =
        viewModelScope.launch {
            if (isInitialLoad) {
                _isLoading.value = true
            }

            try {
                val packages = withContext(Dispatchers.IO) {
                    // The clone picked here may have been removed from the phone since.
                    val chosen = Config.getCurrentPackage()
                    val gone = chosen != GRINDR_PACKAGE_NAME && !AppCloneUtils.isInstalled(context, chosen)
                    Config.initialize(
                        if (gone) GRINDR_PACKAGE_NAME else null,
                        BridgeSettingsBackend(GrindrPlus.bridgeClient)
                    )
                    // Adds what these settings don't have yet (another app, an older file).
                    HookManager().registerHooks(false)
                    TaskManager().registerTasks(false)
                    Config.getAvailablePackages(context)
                }
                _availablePackages.value = packages
                _currentPackage.value = Config.getCurrentPackage()

                // From the code, not from the file: that may hold old names and descriptions.
                val hookSettings = HookManager.createHooks()
                    .filterNot { it.hookName in hookHideList }
                    .map { hook ->
                        SwitchSetting(
                            id = hook.hookName,
                            title = hook.hookName,
                            description = hook.hookDesc,
                            isChecked = Config.isHookEnabled(hook.hookName),
                            onCheckedChange = {
                                viewModelScope.launch { Config.setHookEnabled(hook.hookName, it) }
                            }
                        )
                    }

                val tasks = TaskManager.createTasks().associate { it.id to it.description }
                val taskSettings = tasks.map { (taskId, description) ->
                    SwitchSetting(
                        id = taskId,
                        title = taskId,
                        description = description,
                        isChecked = Config.isTaskEnabled(taskId),
                            onCheckedChange = { viewModelScope.launch { Config.setTaskEnabled(taskId, it) } }
                    )
                } + tasks.map { (taskId, _) ->
                    ButtonSetting(
                        id = "trigger_${taskId.lowercase().replace(" ", "_")}",
                        title = "Trigger $taskId Now",
                        buttonLabel = "Run",
                        onClick = {
                            val asked = GrindrPlus.bridgeClient.requestTaskRun(Config.getCurrentPackage(), taskId)
                            Toast.makeText(
                                context,
                                if (asked) "Asked Grindr to run it" else "Open Grindr first, then try again",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                } + listOf(
                    TextSetting(
                        id = "always_online_interval_mins",
                        title = "Always Online interval (mins)",
                        description = "How often to fetch cascade to stay online (default: 15)",
                        value = (Config.get("always_online_interval_mins", 15) as Number).toString(),
                        onValueChange = {
                            val value = it.toIntOrNull() ?: 15
                            viewModelScope.launch { Config.put("always_online_interval_mins", value) }
                        },
                        keyboardType = KeyboardType.Number,
                        validator = { input ->
                            val value = input.toIntOrNull()
                            when {
                                value == null || value <= 0 -> "Must be a positive number"
                                else -> null
                            }
                        }
                )) 
                val experimentalUiSettings = listOf(


                    SwitchSetting(
                        id = "side_profile_link",
                        title = "Side Profile Link",
                        description = "Enable the new side profile drawer. Unsure of what it does.",
                        isChecked = Config.get("side_profile_link", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("side_profile_link", it) }
                        }
                    )
                )

                val otherSettings = mutableListOf(
                    SwitchSetting(
                        id = "auto_update_spoof",
                        title = "Auto-update spoofed version",
                        description = "Keep the spoofed Grindr version current automatically from the GrindrPlus server. " +
                                "Turn off to lock in your own values below.",
                        isChecked = Config.get("auto_update_spoof", true) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("auto_update_spoof", it) }
                        }
                    ),
                    TextSetting(
                        id = "spoofed_version_name",
                        title = "Spoofed Version Name",
                        description = "Simulate a specific Grindr version (default: 26.9.1). Clear to disable spoofing. " +
                                "Overwritten by the server while auto-update is on. Needs \"Disable updates\" to be on.",
                        value = Config.get("spoofed_version_name", "26.9.1") as String,
                        onValueChange = {
                            val trimmed = it.trim()
                            viewModelScope.launch { Config.put("spoofed_version_name", trimmed) }
                        },
                        validator = ::validateSpoofedVersionName
                    ),
                    TextSetting(
                        id = "spoofed_version_code",
                        title = "Spoofed Version Code",
                        description = "Version code corresponding to the name (default: 163471).",
                        value = Config.get("spoofed_version_code", "163471") as String,
                        onValueChange = {
                            val trimmed = it.trim()
                            viewModelScope.launch { Config.put("spoofed_version_code", trimmed) }
                        },
                        keyboardType = KeyboardType.Number,
                        validator = ::validateSpoofedVersionCode
                    ),
                    ButtonSetting(
                        id = "refresh_spoofed_version",
                        title = "Fetch latest spoofed version",
                        buttonLabel = "Fetch",
                        onClick = {
                            viewModelScope.launch {
                                Toast.makeText(context, "Fetching latest spoofed version…", Toast.LENGTH_SHORT).show()
                                val outcome = fetchRemoteSpoof(context, force = true)

                                val message = spoofFetchMessage(
                                    outcome = outcome,
                                    live = Config.source == SettingsSource.LIVE,
                                    nameAfter = Config.get("spoofed_version_name", "").toString(),
                                )
                                loadSettings()
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    ),
                    TextSetting(
                        id = "command_prefix",
                        title = "Command Prefix",
                        description = "Change the command prefix (default: /)",
                        value = Config.get("command_prefix", "/") as String,
                        onValueChange = {
                            viewModelScope.launch { Config.put("command_prefix", it) }
                        },
                        validator = { input ->
                            when {
                                input.isBlank() -> "Invalid command prefix"
                                input.length > 1 -> "Command prefix must be a single character"
                                !input.matches(Regex("[^a-zA-Z0-9]")) -> "Command prefix must be a special character"
                                else -> null
                            }
                        }
                    ),
                    TextSetting(
                        id = "date_format",
                        title = "Date Format",
                        description = "Format for displaying dates in the app (default: $DEFAULT_DATE_FORMAT)",
                        value = Config.get("date_format", DEFAULT_DATE_FORMAT) as String,
                        onValueChange = {
                            viewModelScope.launch { Config.put("date_format", it) }
                        },
                        validator = ::validateDateFormat
                    ),
                    TextSetting(
                        id = "online_indicator",
                        title = "Online indicator duration (mins)",
                        description = "Control when the green dot disappears after inactivity (default: $DEFAULT_ONLINE_INDICATOR_MINS)",
                        value = (Config.get("online_indicator", DEFAULT_ONLINE_INDICATOR_MINS) as Number).toString(),
                        onValueChange = {
                            val value = it.toIntOrNull() ?: DEFAULT_ONLINE_INDICATOR_MINS
                            viewModelScope.launch { Config.put("online_indicator", value) }
                        },
                        keyboardType = KeyboardType.Number,
                        validator = { input ->
                            val value = input.toIntOrNull()
                            if (value == null || value <= 0) "Duration must be a positive number" else null
                        }
                    ),
                    TextSetting(
                        id = WebSocketAlive.KEEP_ALIVE_MINUTES_KEY,
                        title = "Keep Alive WebSocket duration (mins)",
                        description = "How long to keep the connection alive after Grindr loses focus (default: ${WebSocketAlive.DEFAULT_KEEP_ALIVE_MINUTES})",
                        value = (Config.get(WebSocketAlive.KEEP_ALIVE_MINUTES_KEY, WebSocketAlive.DEFAULT_KEEP_ALIVE_MINUTES) as Number).toString(),
                        onValueChange = {
                            val value = it.toIntOrNull() ?: WebSocketAlive.DEFAULT_KEEP_ALIVE_MINUTES
                            viewModelScope.launch { Config.put(WebSocketAlive.KEEP_ALIVE_MINUTES_KEY, value) }
                        },
                        keyboardType = KeyboardType.Number,
                        validator = { input ->
                            val value = input.toIntOrNull()
                            when {
                                value == null || value <= 0 -> "Duration must be a positive number"
                                value > WebSocketAlive.MAX_KEEP_ALIVE_MINUTES -> "Duration must be ${WebSocketAlive.MAX_KEEP_ALIVE_MINUTES} minutes (24h) or less"
                                else -> null
                            }
                        },
                        helpText = "Note: Actual value will differ by up to 10% for anti-block purposes."
                    ),
                    SwitchSetting(
                        id = "show_bmi_in_profile",
                        title = "Show BMI in Profile",
                        description = "Display BMI in the profile section",
                        isChecked = Config.get("show_bmi_in_profile", true) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("show_bmi_in_profile", it) }
                        }
                    ),
                    TextSettingWithButtons(
                        id = "android_device_id",
                        title = "Android Device ID",
                        description = "Change the Android Device ID. Needs \"Ban management\" to be on.",
                        value = Config.get("android_device_id", "") as String,
                        onValueChange = {
                            viewModelScope.launch { Config.put("android_device_id", it) }
                        },
                        validator = { input ->
                            when {
                                input.isBlank() -> null
                                input.length != 16 -> "Android Device ID must be 16 characters long"
                                !input.matches(Regex("[0-9a-fA-F]+")) -> "Android Device ID must be a hexadecimal string"
                                else -> null
                            }
                        },
                        buttons = listOf(
                            ButtonAction("Generate") {
                                val uuid = java.util.UUID.randomUUID()
                                val newDeviceId = uuid.toString().replace("-", "").substring(0, 16)
                                Toast.makeText(context, "New ID filled in. Press Save to use it.", Toast.LENGTH_SHORT).show()
                                newDeviceId
                            }
                        )

                    ),
                    SwitchSetting(
                        id = "enable_cookie_tap",
                        title = "Enable Cookie Tap",
                        description = "Enable the ability to send cookie taps to other users (they'll see them)",
                        isChecked = Config.get("enable_cookie_tap", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("enable_cookie_tap", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "enable_vip_flag",
                        title = "Enable Star Section",
                        description = "Enables what looks like a recommendation section next to Browse",
                        isChecked = Config.get("enable_vip_flag", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("enable_vip_flag", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "disable_profile_swipe",
                        title = "Disable profile swipe",
                        description = "Disable profile swipe and open profile on click",
                        isChecked = Config.get("disable_profile_swipe", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("disable_profile_swipe", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "force_old_anti_block_behavior",
                        title = "Force old AntiBlock behavior",
                        description = "Use the old AntiBlock behavior (don't use this, required for testing)",
                        isChecked = Config.get("force_old_anti_block_behavior", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("force_old_anti_block_behavior", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "anti_block_use_toasts",
                        title = "Use toasts for AntiBlock hook",
                        description = "Instead of receiving Android notifications, use toasts for block/unblock notifications",
                        isChecked = Config.get("anti_block_use_toasts", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("anti_block_use_toasts", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "save_chat_videos",
                        title = "Save chat videos",
                        description = "Newer Grindr only: keep a copy of each chat video you play",
                        isChecked = Config.get("save_chat_videos", true) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("save_chat_videos", it) }
                        }
                    ),
                    SwitchSetting(
                        id = "reset_database",
                        title = "Reset local database on next start",
                        description = "Deletes saved places, phrases, saved photos and videos, album copies " +
                                "and the block-check list the next time Grindr starts",
                        isChecked = Config.get("reset_database", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch {
                                // Tells this request from earlier ones, so each one runs only once.
                                if (it) Config.put("reset_database_request", System.currentTimeMillis())
                                Config.put("reset_database", it)
                            }
                        }
                    ),
                    SwitchSetting(
                        id = "do_gui_safety_checks",
                        title = "Do GUI safety checks",
                        description = "Prevent graphic glitches when applying GUI based hooks",
                        isChecked = Config.get("do_gui_safety_checks", true) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("do_gui_safety_checks", it) }
                        }
                    )
                )

                val managerSettings = mutableListOf<Setting>(
                    SwitchSetting(
                        id = ServiceRules.SWITCH_KEY,
                        title = "Keep GrindrPlus running",
                        description = "Starts with the phone and comes back if Android stops it. " +
                                "Off: it starts when you open Grindr or GrindrPlus, and stays until Android ends it.",
                        isChecked = Config.get(ServiceRules.SWITCH_KEY, true) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch {
                                Config.put(ServiceRules.SWITCH_KEY, it)
                                withContext(Dispatchers.IO) { ServiceKeeper.switchChanged(context, it) }
                            }
                        }
                    ),
                    TextSetting(
                        id = "news_fetch_interval_hours",
                        title = "News Fetch Interval (hours)",
                        description = "How often to check for news in the background. Set to 0 to disable automatic fetching (manual only).",
                        value = (Config.get("news_fetch_interval_hours", 6) as Number).toString(),
                        onValueChange = {
                            val value = it.toLongOrNull() ?: 6L
                            viewModelScope.launch { Config.put("news_fetch_interval_hours", value) }
                        },
                        keyboardType = KeyboardType.Number,
                        validator = { input ->
                            val value = input.toLongOrNull()
                            if (value == null || value < 0) "Must be 0 (manual only) or a positive number" else null
                        }
                    ),
                    TextSettingWithButtons(
                        id = "maps_api_key",
                        title = "Maps API Key",
                        description = "Use a custom Maps API Key when using Grindr Plus with LSPatch",
                        value = Config.get("maps_api_key", "") as String,
                        onValueChange = {
                            viewModelScope.launch { Config.put("maps_api_key", it.trim()) }
                        },
                        validator = { null },
                        buttons = listOf(
                            ButtonAction("Test") { typed ->
                                val apiKey = typed.trim()
                                if (apiKey.isBlank()) {
                                    Toast.makeText(context, "Please enter an API key first", Toast.LENGTH_SHORT).show()
                                } else {
                                    testMapsApiKey(
                                        context,
                                        viewModelScope,
                                        apiKey,
                                        ::showApiKeyTestDialog
                                    )
                                }
                                null
                            }
                        )
                    ),
                    SwitchSetting(
                        id = "discreet_icon",
                        title = "Camouflage app",
                        description = "Hide the app icon and use a different name. " +
                                "To get back in, type 53 × = in the calculator.",
                        isChecked = Config.get("discreet_icon", AppIconManager(context).isDisguised()) as Boolean,
                        onCheckedChange = ::setCamouflage
                    ),
                    SwitchSetting(
                        id = "disable_permission_checks",
                        title = "Disable permission checks",
                        description = "Disable permission checks on startup (not recommended)",
                        isChecked = Config.get("disable_permission_checks", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("disable_permission_checks", it) }
                        }
                    )
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    managerSettings += SwitchSetting(
                        id = "material_you",
                        title = "Enable dynamic colors",
                        description = "Use Material You colors for the app\nRestart the app to apply changes",
                        isChecked = Config.get("material_you", false) as Boolean,
                        onCheckedChange = {
                            viewModelScope.launch { Config.put("material_you", it) }
                        }
                    )
                }

                val featureGrantingEnabled = Config.isHookEnabled(FeatureGranting.NAME)

                val featureGrantingToggle = SwitchSetting(
                    id = "hook_feature_granting",
                    title = "Feature Granting",
                    description = "Grant all Grindr features. Disable to use the app normally.",
                    isChecked = featureGrantingEnabled,
                    onCheckedChange = {
                        viewModelScope.launch {
                            Config.setHookEnabled(FeatureGranting.NAME, it)
                            loadSettings()
                        }
                    }
                )

                val flagsByCategory = FeatureDefinitions.ALL
                    .sortedWith(compareBy({ it.category }, { it.name }))
                    .groupBy { it.category }

                val featureFlagSubGroups = flagsByCategory.map { (category, defs) ->
                    SettingGroup(
                        id = "feature_flags_${category.lowercase().replace(" ", "_")}",
                        title = "$category (${defs.size})",
                        settings = defs.map { def ->
                            val configKey = FeatureDefinitions.configKey(def.name)
                            val rawValue = Config.get(configKey, def.defaultState.configValue)
                            val currentState = when (rawValue) {
                                is Boolean -> FeatureState.fromLegacyBoolean(rawValue)
                                is String -> FeatureState.fromConfig(rawValue)
                                else -> def.defaultState
                            }
                            TriStateSetting(
                                id = configKey,
                                title = def.name,
                                description = def.description,
                                state = currentState,
                                onStateChange = { newState ->
                                    viewModelScope.launch {
                                        Config.put(configKey, newState.configValue)
                                    }
                                }
                            )
                        },
                        defaultCollapsed = true
                    )
                }

                _settingGroups.value = listOf(
                    SettingGroup(
                        id = "hooks",
                        title = "Manage Hooks",
                        settings = hookSettings,
                        collapsable = false
                    ),
                    SettingGroup(
                        id = "tasks",
                        title = "Manage Tasks",
                        settings = taskSettings,
                        collapsable = false
                    ),
                    SettingGroup(
                        id = "experimental_ui",
                        title = "Experimental UI",
                        settings = experimentalUiSettings,
                        collapsable = false
                    ),
                    SettingGroup(
                        id = "other",
                        title = "Other Settings",
                        settings = otherSettings,
                        collapsable = false
                    ),
                    SettingGroup(
                        id = MANAGER_GROUP_ID,
                        title = "Manager Settings",
                        settings = managerSettings,
                        collapsable = false
                    ),
                    SettingGroup(
                        id = SERVER_GROUP_ID,
                        title = "Grindr server",
                        settings = grindrServerSettings(),
                        collapsable = false
                    ),
                    SettingGroup(
                        id = "feature_flags_debug",
                        title = "Feature Flags Debug",
                        defaultCollapsed = true,
                        headerSetting = featureGrantingToggle,
                        subGroups = featureFlagSubGroups,
                        isDisabled = !featureGrantingEnabled
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The page must stay usable: Import and Reset are what repairs the settings.
                Logger.e("Failed to show the settings: ${e.message}", LogSource.MANAGER)
                Logger.writeRaw(e.stackTraceToString())
                _message.value = "Couldn't show the settings"
            } finally {
                _isLoading.value = false
                isInitialLoad = false
            }
        }
}

/** The "Grindr server" group: saved on the phone straight away, not in the shared settings. */
const val SERVER_GROUP_ID = "grindr_server"

/** The manager's own settings: Grindr doesn't use them. */
private const val MANAGER_GROUP_ID = "manager"

class SettingsViewModelFactory(private val context: Context) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
            return SettingsViewModel(context.applicationContext) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

@Composable
fun rememberViewModel(): SettingsViewModel {
    val context = LocalContext.current
    val factory = remember(context) { SettingsViewModelFactory(context) }
    return viewModel(factory = factory)
}