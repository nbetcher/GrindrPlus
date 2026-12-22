package com.grindrplus.manager

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color.TRANSPARENT
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Arrangement.Center
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment.Companion.CenterHorizontally
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.grindrplus.bridge.NotificationActionReceiver
import com.grindrplus.bridge.ServiceKeeper
import com.grindrplus.bridge.StartTrigger
import com.grindrplus.core.BridgeSettingsBackend
import com.grindrplus.core.Config
import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import com.grindrplus.core.Logger
import com.grindrplus.manager.MainNavItem.Home
import com.grindrplus.manager.ui.CalculatorScreen
import com.grindrplus.manager.ui.LogsScreen
import com.grindrplus.manager.ui.HomeScreen
import com.grindrplus.manager.ui.InstallPage
import com.grindrplus.manager.ui.NotificationScreen
import com.grindrplus.manager.ui.SettingsScreen
import com.grindrplus.manager.ui.theme.GrindrPlusTheme
import com.grindrplus.manager.utils.AppIconManager
import com.grindrplus.manager.utils.FileOperationHandler
import com.grindrplus.manager.utils.isLSPosed
import com.grindrplus.utils.HookManager
import com.grindrplus.utils.TaskManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import timber.log.Timber.DebugTree


internal const val TAG = "GrindrPlus"

sealed class MainNavItem(
    val icon: ImageVector? = null,
    var title: String,
    val composable: @Composable PaddingValues.(Activity) -> Unit,
) {
    data object Settings :
        MainNavItem(Icons.Filled.Settings, "Settings", { SettingsScreen() })

    data object InstallPage :
        MainNavItem(Icons.Rounded.Download, "Install", { InstallPage(it, this) })

    data object Home : MainNavItem(Icons.Rounded.Home, "Home", { HomeScreen(this) })

    data object BlockLog : MainNavItem(Icons.Filled.History, "Logs", { LogsScreen(this) })

    data object Notifications :
        MainNavItem(Icons.Filled.Newspaper, "News", { NotificationScreen(this) })

    // data object Albums : MainNavItem(Icons.Rounded.PhotoAlbum, "Albums", { ComingSoon() })
    // data object Experiments : MainNavItem(Icons.Rounded.Science, "Experiments", { ComingSoon() })

    companion object {
        val VALUES by lazy {
            listOf(InstallPage, BlockLog, Home, Notifications, Settings)
        }
    }
}

/** Why Grindr must be uninstalled before our version can be installed. */
enum class UninstallReason { SIGNATURE, NEWER_VERSION }

/**
 * What the screen must remember when it is rebuilt (rotation, dark mode). Not kept when the app
 * is closed: opening it again must show the calculator again.
 */
class MainViewModel : ViewModel() {
    /** True once the first start-up is through; a rebuilt screen must not lock itself again. */
    var started = false

    var serviceBound by mutableStateOf(false)
    val calculatorScreen = mutableStateOf(false)
    var firstLaunchDialog by mutableStateOf(false)
    var patchInfoDialog by mutableStateOf(false)
    var showPermissionDialog by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    companion object {
        /** Set when an install failed for that reason: shows the uninstall dialog. */
        val uninstallReason = mutableStateOf<UninstallReason?>(null)

        /** The permission questions come once per process, not at every rotation. */
        private var startupChecksDone = false
    }

    private val state: MainViewModel by viewModels()
    private lateinit var receiver: NotificationActionReceiver

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Logger.i("Notification permission granted")
        } else {
            Logger.w("Notification permission denied")
        }
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            when {
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED -> {
                    // Permission already granted
                    Logger.d("Notification permission already granted")
                }

                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) -> {
                    state.showPermissionDialog = true
                }

                else -> {
                    requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }

    private fun checkUnknownSourcesPermission() {
        if (packageManager.canRequestPackageInstalls()) return

        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = "package:$packageName".toUri()
        }
        try {
            startActivity(intent)
            Toast.makeText(
                this,
                "Please allow unknown sources for GrindrPlus",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: ActivityNotFoundException) {
            // Some devices don't have this page. Android asks again when an install starts.
            Logger.w("No settings page for unknown sources: ${e.message}")
        }
    }

    /** Asks for the permissions the manager needs. Not while the calculator is shown. */
    private fun runStartupChecks() {
        if (startupChecksDone) return
        startupChecksDone = true
        if (Config.get("disable_permission_checks", false) as Boolean) return

        checkNotificationPermission()
        // With LSPosed the manager usually installs nothing.
        if (!isLSPosed()) checkUnknownSourcesPermission()
    }

    private fun registerNotificationReceiver() {
        try {
            receiver = NotificationActionReceiver()
            val intentFilter = IntentFilter().apply {
                addAction("com.grindrplus.COPY_ACTION")
                addAction("com.grindrplus.VIEW_PROFILE_ACTION")
                addAction("com.grindrplus.CUSTOM_ACTION")
                addAction("com.grindrplus.DEFAULT_ACTION")
            }
            ContextCompat.registerReceiver(
                applicationContext,
                receiver,
                intentFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            Logger.i("Registered notification action receiver")
        } catch (e: Exception) {
            Logger.e("Failed to register receiver: ${e.message}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Timber.forest().isEmpty()) Timber.plant(DebugTree())
        FileOperationHandler.init(this, freshStart = savedInstanceState == null)
        registerNotificationReceiver()

        val isSystemInDarkTheme = resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES

        val statusBarStyle = if (isSystemInDarkTheme) {
            SystemBarStyle.dark(TRANSPARENT)
        } else {
            SystemBarStyle.light(TRANSPARENT, TRANSPARENT)
        }

        val navigationBarStyle = if (isSystemInDarkTheme) {
            SystemBarStyle.dark(TRANSPARENT)
        } else {
            SystemBarStyle.light(TRANSPARENT, TRANSPARENT)
        }

        enableEdgeToEdge(
            statusBarStyle = statusBarStyle,
            navigationBarStyle = navigationBarStyle
        )

        setContent {
            LaunchedEffect(Unit) {
                // A rebuilt screen goes on where it was. Without settings it tries again.
                if (state.started && Config.isConfigLoaded) return@LaunchedEffect

                // One client per process (application context), reused when the screen is recreated.
                // The callback can come after this screen is gone: nothing in it may need it.
                val bridgeClient = ManagerProcess.bridgeClient(this@MainActivity)
                bridgeClient.connectAsync { connected ->
                    if (!connected) {
                        Toast.makeText(
                            applicationContext,
                            "Couldn't load settings. Changes won't be saved.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    ManagerProcess.scope.launch {
                        // Not on the main thread: a first start saves every hook's switch, one by
                        // one, each written through to the disk.
                        withContext(Dispatchers.IO) {
                            Logger.initialize(applicationContext, bridgeClient, false)
                            Config.initialize(null, BridgeSettingsBackend(bridgeClient))
                            HookManager().registerHooks(false)
                            TaskManager().registerTasks(false)
                        }

                        // Without settings the launcher icon tells whether to hide behind the calculator.
                        val iconManager = AppIconManager(applicationContext)
                        val discreet = Config.get("discreet_icon", iconManager.isDisguised()) as Boolean
                        if (!state.started) {
                            state.calculatorScreen.value = discreet
                            if (Config.get("first_launch", true) as Boolean) {
                                state.firstLaunchDialog = true
                                state.patchInfoDialog = true
                            }
                            state.started = true
                        }
                        state.serviceBound = true

                        // Last: a backup brings the setting back but not the icon, and turning the
                        // disguise on makes Android close the open screen.
                        if (Config.isConfigLoaded) iconManager.matchSetting(discreet)
                    }
                }
            }

            LaunchedEffect(state.serviceBound, state.calculatorScreen.value) {
                if (state.serviceBound && !state.calculatorScreen.value) runStartupChecks()
            }

            if (!state.serviceBound) {
                return@setContent
            }

            GrindrPlusTheme(
                dynamicColor = Config.get("material_you", false) as Boolean,
            ) {
                if (state.calculatorScreen.value) {
                    CalculatorScreen(state.calculatorScreen)
                    return@GrindrPlusTheme
                }

                if (state.showPermissionDialog) {
                    Dialog(
                        onDismissRequest = { state.showPermissionDialog = false }
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                verticalArrangement = Center
                            ) {
                                Text(
                                    text = "Notification Permission",
                                    style = MaterialTheme.typography.headlineSmall,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = "GrindrPlus needs notification permission to alert you when someone blocks or unblocks you.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { state.showPermissionDialog = false },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Not now")
                                    }

                                    Button(
                                        onClick = {
                                            state.showPermissionDialog = false
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Grant Access")
                                    }
                                }
                            }
                        }
                    }
                }

                if (state.firstLaunchDialog) {
                    Dialog(
                        onDismissRequest = { state.firstLaunchDialog = false }) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                verticalArrangement = Center
                            ) {
                                Text(
                                    text = "Welcome to GrindrPlus!",
                                    style = MaterialTheme.typography.headlineSmall,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = "GrindrPlus doesn't collect any usage data.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Button(
                                    onClick = { state.firstLaunchDialog = false },
                                    modifier = Modifier
                                        .align(CenterHorizontally)
                                        .padding(top = 16.dp)
                                ) {
                                    Text("Ok, got it")
                                }
                            }
                        }
                    }

                    return@GrindrPlusTheme
                }

                uninstallReason.value?.let { reason ->
                    Dialog(
                        onDismissRequest = { uninstallReason.value = null }
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(24.dp),
                                verticalArrangement = Center
                            ) {
                                Text(
                                    text = "Installation Error",
                                    style = MaterialTheme.typography.headlineSmall,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = when (reason) {
                                        UninstallReason.SIGNATURE ->
                                            "The installation failed because the app signatures don't match."
                                        UninstallReason.NEWER_VERSION ->
                                            "A newer Grindr is installed. Android can't put an older version over it."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = "Please uninstall Grindr manually first, then try the installation again.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = "Uninstalling also deletes what is stored in Grindr on this phone: " +
                                            "saved places, saved phrases, saved photos and videos, and the album backup. " +
                                            "You will have to log in again.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                                    Text(
                                        text = "If you have Grindr installed in the Secure Folder, PLEASE UNINSTALL IT from there as well.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(bottom = 16.dp)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { uninstallReason.value = null },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Cancel")
                                    }

                                    Button(
                                        onClick = {
                                            try {
                                                val intent = Intent(Intent.ACTION_DELETE)
                                                intent.data = "package:$GRINDR_PACKAGE_NAME".toUri()
                                                startActivity(intent)
                                                uninstallReason.value = null
                                            } catch (e: Exception) {
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "Error: ${e.localizedMessage}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Uninstall")
                                    }
                                }
                            }
                        }
                    }
                }

                if (state.patchInfoDialog) {
                    // Only now the first start is over: closing the app earlier shows them again.
                    val closePatchInfo = {
                        state.patchInfoDialog = false
                        Config.put("first_launch", false)
                    }
                    Dialog(
                        onDismissRequest = closePatchInfo) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                verticalArrangement = Center
                            ) {
                                Text(
                                    text = "Installation Method",
                                    style = MaterialTheme.typography.headlineSmall,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Text(
                                    text = "• If you were using LSPatch previously, go to the Install section and install the latest version.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                )

                                Text(
                                    text = buildAnnotatedString {
                                        append("• If you were using LSPosed, make sure the module is enabled in the LSPosed manager and Grindr app is within its scope. ")

                                        withStyle(style = SpanStyle(textDecoration = TextDecoration.Underline)) {
                                            append("Do not use the Install section if you're using LSPosed.")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(bottom = 16.dp)
                                )

                                Button(
                                    onClick = closePatchInfo,
                                    modifier = Modifier
                                        .align(CenterHorizontally)
                                        .padding(top = 8.dp)
                                ) {
                                    Text("Understood")
                                }
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val navController = rememberNavController()

                    Scaffold(
                        topBar = {
                        },
                        content = { innerPadding ->
                            NavHost(
                                navController,
                                startDestination = Home.toString()
                            ) {
                                for (item in MainNavItem.VALUES) {
                                    composable(item.toString()) {
                                        item.composable(
                                            innerPadding,
                                            this@MainActivity
                                        )
                                    }
                                }
                            }
                        },
                        bottomBar = {
                            BottomAppBar(modifier = Modifier) {
                                var selectedItem by remember { mutableIntStateOf(0) }
                                var currentRoute =
                                    navController.currentBackStackEntryAsState().value?.destination?.route
                                        ?: Home.toString()

                                MainNavItem.VALUES.forEachIndexed { index, navigationItem ->
                                    if (navigationItem.toString() == currentRoute) {
                                        selectedItem = index
                                    }
                                }

                                NavigationBar {
                                    MainNavItem.VALUES.forEachIndexed { index, item ->
                                        NavigationBarItem(
                                            alwaysShowLabel = true,
                                            icon = {
                                                Icon(
                                                    item.icon!!,
                                                    contentDescription = item.title
                                                )
                                            },
                                            label = { Text(item.title) },
                                            selected = selectedItem == index,
                                            onClick = {
                                                selectedItem = index
                                                currentRoute = item.toString()
                                                navController.navigateItem(item)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The screens only bind the service; this makes it stay when they are left.
        ManagerProcess.scope.launch(Dispatchers.IO) {
            ServiceKeeper.react(applicationContext, StartTrigger.MANAGER_OPENED)
        }
    }

    override fun onDestroy() {
        // ManagerProcess.scope is shared by the whole process and is not cancelled here:
        // a recreated screen must still be able to install, and a running install goes on.
        try {
            if (::receiver.isInitialized) {
                applicationContext.unregisterReceiver(receiver)
                Logger.i("Unregistered notification action receiver")
            }
        } catch (e: Exception) {
            Logger.e("Error unregistering receiver: ${e.message}")
        }
        super.onDestroy()
    }
}

fun NavController.navigateItem(item: MainNavItem) {
    navigate(item.toString()) {
        graph.startDestinationRoute?.let { route ->
            popUpTo(route) {
                saveState = true
            }
        }

        launchSingleTop = true
        restoreState = true
    }
}

