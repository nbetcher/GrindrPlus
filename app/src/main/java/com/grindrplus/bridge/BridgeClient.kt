package com.grindrplus.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.UserHandle
import com.grindrplus.BuildConfig
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The manager app's own client for [BridgeService]. Grindr talks to the manager through
 * [com.grindrplus.core.connections.ManagerLink] instead.
 */
class BridgeClient(private val context: Context) {
    @Volatile private var bridgeService: IBridgeService? = null
    private val isBound = AtomicBoolean(false)
    private val isBinding = AtomicBoolean(false)
    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val bindingExecutor = Executors.newSingleThreadExecutor()
    private val bindingHandler: Handler? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            null
        } else {
            Handler(HandlerThread("BridgeClientThread").apply { start() }.looper)
        }
    }
    @Volatile private var pendingConnection = CompletableDeferred<Boolean>()

    companion object {
        const val CONNECTION_TIMEOUT_MS = 5000L
    }

    init {
        Logger.initialize(context, this, false)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bridgeService = IBridgeService.Stub.asInterface(binder)
            isBound.set(true)
            isBinding.set(false)
            pendingConnection.complete(true)
            Logger.i("Connected to bridge service", LogSource.BRIDGE)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridgeService = null
            isBound.set(false)
            pendingConnection = CompletableDeferred()
            Logger.i("Disconnected from bridge service", LogSource.BRIDGE)
            // The binding stays; Android reconnects it when the service comes back.
        }
    }

    fun isConnected(): Boolean = isBound.get()

    fun getService(): IBridgeService? = bridgeService

    fun connectAsync(onConnected: ((Boolean) -> Unit)? = null) {
        coroutineScope.launch {
            val result = connect()
            withContext(Dispatchers.Main) {
                onConnected?.invoke(result)
            }
        }
    }

    suspend fun connect(): Boolean {
        if (isBound.get()) return true

        if (isBinding.compareAndSet(false, true)) {
            val intent = Intent().apply {
                setClassName(BuildConfig.APPLICATION_ID, BridgeService::class.java.name)
            }

            val bound = try {
                bindServiceOffMainThread(context, intent, connection, bindingExecutor, bindingHandler)
            } catch (e: Exception) {
                Logger.e("Error binding service: ${e.message}", LogSource.BRIDGE)
                false
            }

            if (!bound) {
                Logger.w("bindService returned false", LogSource.BRIDGE)
                isBinding.set(false)
                return false
            }
        }

        val connected = withTimeoutOrNull(CONNECTION_TIMEOUT_MS) {
            pendingConnection.await()
        } ?: false

        if (!connected) {
            Logger.w("Connection timeout", LogSource.BRIDGE)
            isBinding.set(false)
        }
        return connected
    }

    fun unbind() {
        if (isBound.getAndSet(false)) {
            try {
                context.unbindService(connection)
                bridgeService = null
            } catch (e: Exception) {
                Logger.e("Error unbinding service: ${e.message}", LogSource.BRIDGE)
            }
        }
    }

    fun getConfig(): JSONObject? {
        val service = bridgeService ?: run {
            Logger.w("Cannot get config, service not bound", LogSource.BRIDGE)
            return null
        }

        return try {
            service.config?.let { JSONObject(it) }
        } catch (e: IllegalStateException) {
            // The settings file is blank or damaged: "not loaded" (Reset or Import repairs it).
            Logger.e("Settings file can't be used: ${e.message}", LogSource.BRIDGE)
            null
        } catch (e: Exception) {
            Logger.e("Error getting config: ${e.message}", LogSource.BRIDGE)
            null
        }
    }

    /**
     * Sends settings changes ([com.grindrplus.core.ConfigPatch] format) to apply to the current file.
     * Throws when they weren't saved.
     */
    fun applyConfigPatch(patch: JSONArray) {
        val service = bridgeService ?: throw IllegalStateException("Not connected")
        service.applyConfigPatch(patch.toString())
    }

    /**
     * Replaces ALL settings (Reset / Import). Ordinary changes use [applyConfigPatch].
     * Throws when they weren't saved.
     */
    fun setConfig(config: JSONObject) {
        val service = bridgeService ?: throw IllegalStateException("Not connected")
        service.setConfig(config.toString(4))
    }

    /** `null` when the list can't be read right now (not "nothing recorded"). */
    fun getBlockEvents(): JSONArray? {
        val service = bridgeService ?: run {
            Logger.w("Cannot get block events, service not bound", LogSource.BRIDGE)
            return null
        }

        return try {
            service.blockEvents?.let { JSONArray(it) }
        } catch (e: Exception) {
            Logger.e("Error getting block events: ${e.message}", LogSource.BRIDGE)
            null
        }
    }

    fun clearBlockEvents() {
        val service = bridgeService ?: run {
            Logger.w("Cannot clear block events, service not bound", LogSource.BRIDGE)
            return
        }

        try {
            service.clearBlockEvents()
        } catch (e: Exception) {
            Logger.e("Error clearing block events: ${e.message}", LogSource.BRIDGE)
        }
    }

    /** `null` when the list can't be read right now (not "nothing recorded"). */
    fun getTaskRuns(): JSONArray? {
        val service = bridgeService ?: run {
            Logger.w("Cannot get task runs, service not bound", LogSource.BRIDGE)
            return null
        }

        return try {
            service.taskRuns?.let { JSONArray(it) }
        } catch (e: Exception) {
            Logger.e("Error getting task runs: ${e.message}", LogSource.BRIDGE)
            null
        }
    }

    fun clearTaskRuns() {
        val service = bridgeService ?: run {
            Logger.w("Cannot clear task runs, service not bound", LogSource.BRIDGE)
            return
        }

        try {
            service.clearTaskRuns()
        } catch (e: Exception) {
            Logger.e("Error clearing task runs: ${e.message}", LogSource.BRIDGE)
        }
    }

    /** Asks the running Grindr app [packageName] to run [taskId] now; `false` when it didn't get through. */
    fun requestTaskRun(packageName: String, taskId: String): Boolean {
        val service = bridgeService ?: run {
            Logger.w("Cannot request task run, service not bound", LogSource.BRIDGE)
            return false
        }

        return try {
            service.requestTaskRun(packageName, taskId)
        } catch (e: Exception) {
            Logger.e("Error requesting task run: ${e.message}", LogSource.BRIDGE)
            false
        }
    }
}

/**
 * Binds so that [connection]'s callbacks never land on the main looper: through [executor]
 * on API 29+, and through [handler] below that. If the pre-29 handler route isn't available,
 * falls back to a plain bind (callbacks on the main looper).
 */
internal fun bindServiceOffMainThread(
    context: Context,
    intent: Intent,
    connection: ServiceConnection,
    executor: Executor,
    handler: Handler?
): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        return context.bindService(intent, Context.BIND_AUTO_CREATE, executor, connection)
    }

    if (handler != null) {
        try {
            val userHandle = android.os.Process.myUserHandle()
            val method = context.javaClass.getMethod(
                "bindServiceAsUser",
                Intent::class.java,
                ServiceConnection::class.java,
                Int::class.javaPrimitiveType,
                Handler::class.java,
                UserHandle::class.java
            )
            return method.invoke(
                context, intent, connection, Context.BIND_AUTO_CREATE, handler, userHandle
            ) as Boolean
        } catch (e: Exception) {
            Logger.w("Handler bind unavailable, using a plain bind: ${e.message}", LogSource.BRIDGE)
        }
    }

    return context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
}
