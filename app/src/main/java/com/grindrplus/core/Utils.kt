package com.grindrplus.core

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.grindrplus.GrindrPlus
import com.grindrplus.GrindrPlus.context
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.hooks.notify.ChatNotification
import java.lang.reflect.Modifier
import kotlin.math.pow

object Utils {
    /** True when every key in [keys] has a name on the running Grindr version. */
    private fun available(vararg keys: String): Boolean = keys.all { GrindrNames.has(it) }

    private fun showNotAvailable() {
        GrindrPlus.showToast(Toast.LENGTH_LONG, "This isn't available on this Grindr version")
    }

    /** Opens the chat between the user and [otherId], under the id Grindr itself gives it. */
    fun openChat(ownId: String, otherId: String) {
        val id = ChatNotification.between(ownId, otherId) ?: run {
            GrindrPlus.showToast(Toast.LENGTH_LONG, "That isn't a profile ID")
            return
        }
        // Older Grindr versions (26.0.1) build the chat arguments with a profile type; newer ones dropped it.
        if (GrindrNames.has(K.PROFILE_PROFILE_TYPE)) {
            openChatWithProfileType(id, ownId, otherId)
        } else {
            openChatWithoutProfileType(id, ownId, otherId)
        }
    }

    private fun openChatWithProfileType(id: String, ownId: String, otherId: String) {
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

        try {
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
                ownId,
                otherId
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
        } catch (t: Throwable) {
            Logger.e("Opening the chat failed: ${t.message}")
            GrindrPlus.showToast(Toast.LENGTH_LONG, "Couldn't open the chat")
        }
    }

    /**
     * Opens a chat on Grindr versions whose chat arguments have no profile type (26.28.0 and later). Only the
     * conversation, the entry text and the referrer are filled in; every other input is left empty.
     */
    private fun openChatWithoutProfileType(id: String, ownId: String, otherId: String) {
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
                .newInstance(id, ownId, otherId)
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

    /**
     * The BMI for a weight and height as Grindr shows them, or null when they can't be read. The unit words are
     * translated and can't be relied on: feet and inches are known by the apostrophe, and Grindr uses one unit
     * setting for both values.
     */
    fun bmiFrom(weight: String, height: String): Double? {
        val isMetric = height.none { it in "'\u2019\u2032" }
        val weightNumber = numbers(weight).firstOrNull() ?: return null
        val heightNumbers = numbers(height)
        val first = heightNumbers.firstOrNull() ?: return null
        val heightNumber = if (isMetric) first else first * 12 + (heightNumbers.getOrNull(1) ?: 0)
        if (heightNumber == 0) return null
        return calculateBMI(isMetric, weightNumber.toDouble(), heightNumber.toDouble())
    }

    /** Every whole number in [text], in any script's digits. */
    private fun numbers(text: String): List<Int> = text
        .map { Character.digit(it, 10) }
        .joinToString("") { if (it >= 0) it.toString() else " " }
        .split(" ")
        .mapNotNull { it.toIntOrNull() }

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
}
