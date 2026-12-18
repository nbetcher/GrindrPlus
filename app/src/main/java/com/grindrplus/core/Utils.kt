package com.grindrplus.core

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.GrindrPlus.context
import com.grindrplus.GrindrPlus.httpClient
import com.grindrplus.GrindrPlus.isImportingSomething
import com.grindrplus.core.Constants.NEWLINE
import com.grindrplus.core.connections.HumanDelay
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import de.robv.android.xposed.XposedHelpers.callMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.reflect.Modifier
import kotlin.math.pow

object Utils {
    /** True when every key in [keys] has a name on the running Grindr version. */
    private fun available(vararg keys: String): Boolean = keys.all { GrindrNames.has(it) }

    private fun showNotAvailable() {
        GrindrPlus.showToast(Toast.LENGTH_LONG, "This isn't available on this Grindr version")
    }

    fun openChat(id: String) {
        // Older Grindr versions (26.0.1) build the chat arguments with a profile type; newer ones dropped it.
        if (GrindrNames.has(K.PROFILE_PROFILE_TYPE)) openChatWithProfileType(id) else openChatWithoutProfileType(id)
    }

    private fun openChatWithProfileType(id: String) {
        if (!available(
                K.CHAT_CHAT_ACTIVITY_V2_COMPANION,
                K.CHAT_CHAT_ARGS,
                K.PROFILE_PROFILE_TYPE,
                K.PROFILE_PROFILE_TYPE_FAVORITES,
                K.PROFILE_REFERRER_TYPE,
                K.PROFILE_REFERRER_TYPE_UNIFIED_CASCADE,
                K.CHAT_DIRECT_CONVERSATION_META_DATA
            )
        ) {
            showNotAvailable()
            return
        }

        val chatActivityInnerClass =
            GrindrPlus.loadClass(GrindrNames.name(K.CHAT_CHAT_ACTIVITY_V2_COMPANION))
        val chatArgsClass =
            GrindrPlus.loadClass(GrindrNames.name(K.CHAT_CHAT_ARGS))
        val profileTypeClass =
            GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_PROFILE_TYPE))
        val referrerTypeClass =
            GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_REFERRER_TYPE))
        val conversationMetadataClass =
            GrindrPlus.loadClass(GrindrNames.name(K.CHAT_DIRECT_CONVERSATION_META_DATA))

        val conversationMetadataInstance = conversationMetadataClass.constructors.first().newInstance(
            id,
            id.substringBefore(":"),
            id.substringAfter(":")
        )

        val profileType = profileTypeClass.getField(GrindrNames.name(K.PROFILE_PROFILE_TYPE_FAVORITES)).get(null)
        val refererType = referrerTypeClass.getField(GrindrNames.name(K.PROFILE_REFERRER_TYPE_UNIFIED_CASCADE)).get(null)

        val chatArgsInstance = chatArgsClass.constructors.first().newInstance(
            conversationMetadataInstance,
            "notification_chat_message", // str
            profileType,
            refererType,
            "0xDEADBEEF", // str2
            null,
            false,
            844
        )

        val method = chatActivityInnerClass.declaredMethods.find {
            it.parameterTypes.size == 2 && it.parameterTypes[1] == chatArgsClass
        }

        val intent = method?.invoke(
            null,
            context,
            chatArgsInstance
        ) as Intent?

        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
    }

    /**
     * Opens a chat on Grindr versions whose chat arguments have no profile type (26.28.0 and later). Only the
     * conversation, the entry text and the referrer are filled in; every other input is left empty.
     */
    private fun openChatWithoutProfileType(id: String) {
        if (!available(
                K.CHAT_CHAT_ACTIVITY_V2_COMPANION,
                K.CHAT_CHAT_ARGS,
                K.PROFILE_REFERRER_TYPE,
                K.PROFILE_REFERRER_TYPE_UNIFIED_CASCADE,
                K.CHAT_DIRECT_CONVERSATION_META_DATA
            )
        ) {
            showNotAvailable()
            return
        }

        try {
            val chatActivityInnerClass =
                GrindrPlus.loadClass(GrindrNames.name(K.CHAT_CHAT_ACTIVITY_V2_COMPANION))
            val chatArgsClass =
                GrindrPlus.loadClass(GrindrNames.name(K.CHAT_CHAT_ARGS))
            val referrerTypeClass =
                GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_REFERRER_TYPE))
            val conversationMetadataClass =
                GrindrPlus.loadClass(GrindrNames.name(K.CHAT_DIRECT_CONVERSATION_META_DATA))

            val conversationMetadataInstance = conversationMetadataClass
                .getConstructor(String::class.java, String::class.java, String::class.java)
                .newInstance(id, id.substringBefore(":"), id.substringAfter(":"))
            val refererType =
                referrerTypeClass.getField(GrindrNames.name(K.PROFILE_REFERRER_TYPE_UNIFIED_CASCADE)).get(null)

            val chatArgsInstance =
                newChatArgs(chatArgsClass, conversationMetadataInstance, referrerTypeClass, refererType)
            val method = chatActivityInnerClass.declaredMethods.find {
                Modifier.isStatic(it.modifiers) && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == Context::class.java && it.parameterTypes[1] == chatArgsClass
            }
            if (chatArgsInstance == null || method == null) {
                Logger.e("Couldn't find how to open a chat on this Grindr version")
                showNotAvailable()
                return
            }

            val intent = method.invoke(null, context, chatArgsInstance) as? Intent
            if (intent == null) {
                Logger.e("Grindr gave no screen to open the chat")
                showNotAvailable()
                return
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (t: Throwable) {
            Logger.e("Opening the chat failed: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't open the chat")
        }
    }

    /**
     * Builds Grindr's chat arguments through the constructor that takes every input: the conversation first, then
     * the entry text, and exactly one referrer. Every other input is an object Grindr accepts empty, so it is left
     * empty. Null when no constructor has that shape (Grindr's own short-form constructor is skipped: it is made by
     * the compiler and takes a number that says which inputs to fill in).
     */
    private fun newChatArgs(
        chatArgsClass: Class<*>,
        conversationMetadata: Any,
        referrerTypeClass: Class<*>,
        referrer: Any?
    ): Any? {
        if (referrer == null) return null
        val constructor = chatArgsClass.constructors.firstOrNull { candidate ->
            val types = candidate.parameterTypes
            !candidate.isSynthetic && types.size >= 3 &&
                types[0].isInstance(conversationMetadata) &&
                types[1] == String::class.java &&
                types.count { it == referrerTypeClass } == 1 &&
                types.none { it.isPrimitive }
        } ?: return null
        val inputs = constructor.parameterTypes.mapIndexed { index, type ->
            when {
                index == 0 -> conversationMetadata
                index == 1 -> "notification_chat_message"
                type == referrerTypeClass -> referrer
                else -> null
            }
        }
        return constructor.newInstance(*inputs.toTypedArray())
    }

    fun openProfile(id: String) {
        if (!available(
                K.PROFILE_REFERRER_TYPE,
                K.PROFILE_REFERRER_TYPE_NOTIFICATION,
                K.PROFILE_PROFILES_ACTIVITY_COMPANION
            )
        ) {
            showNotAvailable()
            return
        }

        val referrerTypeClass =
            GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_REFERRER_TYPE))
        val referrerType = referrerTypeClass.getField(GrindrNames.name(K.PROFILE_REFERRER_TYPE_NOTIFICATION)).get(null)
        val profilesActivityInnerClass =
            GrindrPlus.loadClass(GrindrNames.name(K.PROFILE_PROFILES_ACTIVITY_COMPANION))

        Logger.i("ProfilesActivity inner class: $profilesActivityInnerClass")

        val method = profilesActivityInnerClass.declaredMethods.find {
            it.parameterTypes.size == 4 && it.parameterTypes[2] == referrerTypeClass
        }

        if (method == null) {
            Logger.e("Method not found in ProfilesActivity inner class.")
            return
        }

        val intent = method?.invoke(
            null,
            context,
            id,
            referrerType,
            referrerType
        ) as Intent?
        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        context.startActivity(intent)
    }

    fun calculateBMI(isMetric: Boolean, weight: Double, height: Double): Double {
        return if (isMetric) {
            weight / (height / 100).pow(2)
        } else {
            703 * weight / height.pow(2)
        }
    }

    fun w2n(isMetric: Boolean, weight: String): Double {
        return when {
            isMetric -> weight.substringBefore("kg").trim().toDouble()
            else -> weight.substringBefore("lbs").trim().toDouble()
        }
    }

    fun h2n(isMetric: Boolean, height: String): Double {
        return if (isMetric) {
            height.removeSuffix("cm").trim().toDouble()
        } else {
            val (feet, inches) = height.split("'").let {
                it[0].toDouble() to it[1].replace("\"", "").toDouble()
            }
            feet * 12 + inches
        }
    }

    fun safeGetField(obj: Any, fieldName: String): Any? {
        return try {
            obj::class.java.getDeclaredField(fieldName).apply {
                isAccessible = true
            }.get(obj)
        } catch (e: Exception) {
            null
        }
    }

    fun coordsToGeoHash(lat: Double, lon: Double, precision: Int = 12): String {
        return GrindrPlus.loadClass("ch.hsr.geohash.GeoHash")
            .getMethod("geoHashStringWithCharacterPrecision",
                Double::class.java, Double::class.java, Int::class.java)
            .invoke(null, lat, lon, precision) as String
    }

    @SuppressLint("SetTextI18n")
    fun showProgressDialog(
        context: Context,
        message: String,
        onCancel: () -> Unit,
        onRunInBackground: (updateProgress: (Int) -> Unit, onComplete: (Boolean) -> Unit) -> Unit,
        successMessage: String = "All blocks have been imported!",
        failureMessage: String = "Something went wrong. Please try again."
    ) {
        lateinit var dialog: AlertDialog

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            progress = 0
        }

        val textView = TextView(context).apply {
            text = "$message (0%)"
            textSize = 16f
            setPadding(20, 20, 20, 20)
        }

        val cancelButton = Button(context).apply {
            text = "Cancel"
            setOnClickListener {
                onCancel()
                dialog.dismiss()
            }
        }

        val backgroundButton = Button(context).apply {
            text = "Run in Background"
            setOnClickListener {
                dialog.dismiss()
            }
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
            addView(progressBar)
            addView(textView)
            addView(cancelButton)
            addView(backgroundButton)
        }

        dialog = AlertDialog.Builder(context)
            .setCancelable(false)
            .setView(container)
            .create()

        dialog.show()

        onRunInBackground({ progress ->
            progressBar.progress = progress
            textView.text = "$message ($progress%)"
        }) { success ->
            container.removeAllViews()

            val resultIcon = TextView(context).apply {
                text = if (success) "✅" else "❌"
                textSize = 40f
                setPadding(20, 20, 20, 20)
                gravity = android.view.Gravity.CENTER
            }

            val resultMessage = TextView(context).apply {
                text = if (success) successMessage else failureMessage
                textSize = 18f
                setPadding(20, 20, 20, 20)
                gravity = android.view.Gravity.CENTER
            }

            val closeButton = Button(context).apply {
                text = "Close"
                setOnClickListener {
                    dialog.dismiss()
                }
            }

            container.apply {
                addView(resultIcon)
                addView(resultMessage)
                addView(closeButton)
            }
        }
    }

    fun showWarningDialog(context: Context, message: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
        AlertDialog.Builder(context)
            .setTitle("Warning")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("Proceed") { _, _ ->
                onConfirm()
            }
            .setNegativeButton("Cancel") { _, _ ->
                onCancel()
            }
            .create()
            .show()
    }

    fun handleImports(activity: Activity) {
        // Runs for every activity, also where the name table has no entry: then there is nothing to import.
        if (!GrindrNames.has(K.HOME_HOME_ACTIVITY)) return
        val homeActivity = GrindrNames.name(K.HOME_HOME_ACTIVITY)

        if (activity.javaClass.name == homeActivity && !isImportingSomething) {
            val favoritesFile = context.getFileStreamPath("favorites_to_import.txt")
            val blocksFile = context.getFileStreamPath("blocks_to_import.txt")

            if (favoritesFile.exists() || blocksFile.exists()) {
                // Set now, so a second resume while a dialog is up doesn't start another import.
                isImportingSomething = true
            }

            if (favoritesFile.exists() && blocksFile.exists()) {
                showWarningDialog(
                    context = activity,
                    message = "Favorites and Blocks import files detected. GrindrPlus will process the favorites list first. " +
                            "Blocks import will be done on the next app restart.",
                    onConfirm = {
                        val threshold = (Config.get("favorites_import_threshold", "500") as? String)?.toIntOrNull() ?: 500
                        val favorites = favoritesFile.readLines()

                        if (favorites.size > 50 && threshold < 1000) {
                            showWarningDialog(
                                context = activity,
                                message = "High number of favorites and low threshold detected. " +
                                        "Continuing may result in your account being banned. Do you want to proceed?",
                                onConfirm = {
                                    startFavoritesImport(activity, favorites, favoritesFile, threshold)
                                },
                                onCancel = {
                                    isImportingSomething = false
                                    Logger.i("Favorites import canceled by the user.")
                                }
                            )
                        } else {
                            startFavoritesImport(activity, favorites, favoritesFile, threshold)
                        }
                    },
                    onCancel = {
                        isImportingSomething = false
                        Logger.i("Imports canceled by the user.")
                    }
                )
            } else if (favoritesFile.exists()) {
                val threshold = (Config.get("favorites_import_threshold", "500") as? String)?.toIntOrNull() ?: 500
                val favorites = favoritesFile.readLines()

                if (favorites.size > 50 && threshold < 1000) {
                    showWarningDialog(
                        context = activity,
                        message = "High number of favorites and low threshold detected. " +
                                "Continuing may result in your account being banned. Do you want to proceed?",
                        onConfirm = {
                            startFavoritesImport(activity, favorites, favoritesFile, threshold)
                        },
                        onCancel = {
                            isImportingSomething = false
                            Logger.i("Favorites import canceled by the user.")
                        }
                    )
                } else {
                    startFavoritesImport(activity, favorites, favoritesFile, threshold)
                }
            } else if (blocksFile.exists()) {
                val threshold = (Config.get("block_import_threshold", "500") as? String)?.toIntOrNull() ?: 500
                val blocks = blocksFile.readLines()

                if (blocks.size > 100 && threshold < 1000) {
                    showWarningDialog(
                        context = activity,
                        message = "High number of blocks and low threshold detected. " +
                                "Continuing may result in your account being banned. Do you want to proceed?",
                        onConfirm = {
                            startBlockImport(activity, blocks, blocksFile, threshold)
                        },
                        onCancel = {
                            isImportingSomething = false
                            Logger.i("Block import canceled by the user.")
                        }
                    )
                } else {
                    startBlockImport(activity, blocks, blocksFile, threshold)
                }
            }
        }
    }

    private fun startFavoritesImport(
        activity: Activity,
        favorites: List<String>,
        favoritesFile: File,
        threshold: Int
    ) {
        isImportingSomething = true
        try {

            showProgressDialog(
                context = activity,
                message = "Importing favorites...",
                successMessage = "Favorites import completed.",
                failureMessage = "Favorites import failed.",
                onCancel = {
                    isImportingSomething = false
                    Logger.i("Favorites import canceled by the user.")
                },
                onRunInBackground = { updateProgress, onComplete ->
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            // Lines whose calls failed stay in the file for the next run.
                            val failed = mutableListOf<String>()
                            favorites.forEachIndexed { index, line ->
                                val parts = line.split("|||")
                                val profileId = parts.getOrNull(0)?.trim() ?: ""
                                val note = parts.getOrNull(1)?.replace(NEWLINE, "\n") ?: ""
                                val phoneNumber = parts.getOrNull(2)?.replace(NEWLINE, "\n") ?: ""
                                if (profileId.isNotEmpty()) {
                                    var ok = httpClient.favorite(
                                        profileId,
                                        reflectInDb = false
                                    )
                                    if (ok && (note.isNotEmpty() || phoneNumber.isNotEmpty())) {
                                        ok = httpClient.addProfileNote(
                                            profileId,
                                            note,
                                            phoneNumber
                                        )
                                    }
                                    if (!ok) failed.add(line)
                                    HumanDelay.pause("import.favorites", threshold.toLong())
                                }
                                favoritesFile.writeText((failed + favorites.drop(index + 1)).joinToString("\n"))
                                val progress = ((index + 1) * 100) / favorites.size
                                withContext(Dispatchers.Main) { updateProgress(progress) }
                            }

                            finishImport("favorites", favorites.size, failed, favoritesFile, onComplete)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            withContext(NonCancellable + Dispatchers.Main) {
                                val message = "An error occurred while importing favorites: ${e.message ?: "Unknown error"}"
                                GrindrPlus.showToast(Toast.LENGTH_LONG, message)
                                Logger.apply {
                                    e(message)
                                    writeRaw(e.stackTraceToString())
                                }
                                onComplete(false)
                            }
                        } finally {
                            isImportingSomething = false
                        }
                    }
                }
            )
        } catch (e: Exception) {
            isImportingSomething = false
            val message = "An error occurred while importing favorites: ${e.message ?: "Unknown error"}"
            GrindrPlus.showToast(Toast.LENGTH_LONG, message)
            Logger.apply {
                e(message)
                writeRaw(e.stackTraceToString())
            }
        }
    }

    private fun startBlockImport(
        activity: Activity,
        blocks: List<String>,
        blocksFile: File,
        threshold: Int
    ) {
        isImportingSomething = true
        try {
            showProgressDialog(
                context = activity,
                message = "Importing blocks...",
                successMessage = "Block import completed.",
                failureMessage = "Block import failed.",
                onCancel = {
                    isImportingSomething = false
                    Logger.i("Block import canceled by the user.")
                },
                onRunInBackground = { updateProgress, onComplete ->
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            // Lines whose calls failed stay in the file for the next run.
                            val failed = mutableListOf<String>()
                            blocks.forEachIndexed { index, line ->
                                val id = line.trim()
                                if (id.isNotEmpty()) {
                                    val ok = httpClient.blockUser(
                                        id,
                                        reflectInDb = false
                                    )
                                    if (!ok) failed.add(line)
                                    HumanDelay.pause("import.blocks", threshold.toLong())
                                }
                                blocksFile.writeText((failed + blocks.drop(index + 1)).joinToString("\n"))
                                val progress = ((index + 1) * 100) / blocks.size
                                withContext(Dispatchers.Main) { updateProgress(progress) }
                            }

                            finishImport("blocks", blocks.size, failed, blocksFile, onComplete)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            withContext(NonCancellable + Dispatchers.Main) {
                                val message = "An error occurred while importing blocks: ${e.message ?: "Unknown error"}"
                                GrindrPlus.showToast(Toast.LENGTH_LONG, message)
                                Logger.apply {
                                    e(message)
                                    writeRaw(e.stackTraceToString())
                                }
                                onComplete(false)
                            }
                        } finally {
                            isImportingSomething = false
                        }
                    }
                }
            )
        } catch (e: Exception) {
            isImportingSomething = false
            val message = "An error occurred while importing blocks: ${e.message ?: "Unknown error"}"
            GrindrPlus.showToast(Toast.LENGTH_LONG, message)
            Logger.apply {
                e(message)
                writeRaw(e.stackTraceToString())
            }
        }
    }

    /**
     * Ends an import: deletes the file when everything went through, otherwise keeps the
     * failed lines in it and reports the import as failed.
     */
    private suspend fun finishImport(
        what: String,
        total: Int,
        failed: List<String>,
        file: File,
        onComplete: (Boolean) -> Unit
    ) {
        withContext(Dispatchers.Main) {
            if (failed.isEmpty()) {
                file.delete()
                onComplete(true)
            } else {
                file.writeText(failed.joinToString("\n"))
                val message = "Imported ${total - failed.size} of $total $what. " +
                        "${failed.size} failed and will be tried again next time."
                GrindrPlus.showToast(Toast.LENGTH_LONG, message)
                Logger.w(message)
                onComplete(false)
            }
        }
    }
}
