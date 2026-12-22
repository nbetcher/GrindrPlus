package com.grindrplus.hooks

import com.grindrplus.GrindrPlus
import com.grindrplus.core.grindr.GrindrNames
import com.grindrplus.core.grindr.K
import com.grindrplus.persistence.model.SavedPhraseEntity
import com.grindrplus.utils.Hook
import com.grindrplus.utils.RetrofitUtils
import com.grindrplus.utils.RetrofitUtils.isDELETE
import com.grindrplus.utils.RetrofitUtils.isGET
import com.grindrplus.utils.RetrofitUtils.isPOST
import com.grindrplus.utils.grindrUnit
import com.grindrplus.core.*
import de.robv.android.xposed.XposedHelpers.getObjectField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.lang.reflect.Constructor
import java.lang.reflect.Proxy

class LocalSavedPhrases : Hook(
    "Local saved phrases",
    "Save unlimited phrases locally"
) {
    // Names are read when used: the name table may not be installed when the hook is created.
    private val phrasesRestService get() = GrindrNames.name(K.PHRASES_REST_SERVICE) // search for 'v3/me/prefs'
    private val createSuccessResult get() = GrindrNames.name(K.RETROFIT_RESULT_SUCCESS) // search for 'Success(successValue='
    private val chatRestService get() = GrindrNames.name(K.CHAT_REST_SERVICE) // search for '"v4/chat/conversation/{conversationId}"'
    private val addSavedPhraseResponse get() = GrindrNames.name(K.CHAT_ADD_SAVED_PHRASE_RESPONSE)
    private val phrasesResponse get() = GrindrNames.name(K.PHRASES_PHRASES_RESPONSE)
    private val phraseModel get() = GrindrNames.name(K.PHRASES_PHRASE)

    override fun init() {
        logi("Initializing Local Saved Phrases Hook...")

        val chatRestServiceClass = findClass(chatRestService)
        val createSuccess = findClass(createSuccessResult).constructors.firstOrNull() ?: run {
            loge("Failed to find Success result constructor (check obfuscation)")
            return
        }
        val phrasesRestServiceClass = findClass(phrasesRestService)

        RetrofitUtils.hookCreate { param ->
            val service = param.getResult()
            if (service != null) {
                param.setResult(when {
                    chatRestServiceClass.isAssignableFrom(service.javaClass) -> {
                        logd("Proxying ChatRestService for local storage")
                        createChatRestServiceProxy(service, createSuccess)
                    }

                    phrasesRestServiceClass.isAssignableFrom(service.javaClass) -> {
                        logd("Proxying PhrasesRestService for local retrieval")
                        createPhrasesRestServiceProxy(service, createSuccess)
                    }

                    else -> service
                })
            }
        }
    }

    private fun createChatRestServiceProxy(
        originalService: Any,
        createSuccess: Constructor<*>
    ): Any {
        val savedPhraseConstructor = findClass(addSavedPhraseResponse).constructors.first()
        // Grindr's own "done" value: it doesn't accept the mod's.
        val unit: Any = grindrUnit(GrindrPlus.classLoader) ?: Unit

        val invocationHandler = Proxy.getInvocationHandler(originalService)

        return Proxy.newProxyInstance(
            originalService.javaClass.classLoader,
            arrayOf(findClass(chatRestService))
        ) { proxy, method, args ->
            val handled = handleLocally("chat") { when {
                method.isPOST("v3/me/prefs/phrases") -> {
                    val phrase = getObjectField(
                        args[GrindrNames.arg(K.CHAT_REST_SERVICE_ADD_SAVED_PHRASE_REQUEST)],
                        GrindrNames.name(K.CHAT_ADD_SAVED_PHRASE_REQUEST_PHRASE)
                    ) as String
                    logi("Adding new local phrase: \"$phrase\"")

                    runBlocking {
                        val index = getCurrentPhraseIndex() + 1
                        addPhrase(index, phrase, 0, System.currentTimeMillis())
                        logs("Phrase saved locally with ID: $index")

                        val response = savedPhraseConstructor?.newInstance(index.toString())
                        createSuccess.newInstance(response)
                    }
                }

                method.isDELETE("v3/me/prefs/phrases/{id}") -> {
                    val id = args[GrindrNames.arg(K.CHAT_REST_SERVICE_DELETE_SAVED_PHRASE_ID)] as? String ?: "unknown"
                    logi("Deleting local phrase ID: $id")

                    runBlocking {
                        val index = id.toLongOrNull() ?: getCurrentPhraseIndex()
                        deletePhrase(index)
                        logs("Deleted local phrase ID: $index")
                        createSuccess.newInstance(unit)
                    }
                }

                method.isPOST("v4/phrases/frequency/{id}") -> {
                    val id = args[GrindrNames.arg(K.CHAT_REST_SERVICE_INCREMENT_PHRASE_FREQUENCY_ID)] as? String ?: "0"
                    logd("Incrementing usage frequency for ID: $id")

                    runBlocking {
                        val index = id.toLongOrNull() ?: 0L
                        val phrase = getPhrase(index)
                        if (phrase != null) {
                            updatePhrase(
                                index,
                                phrase.text,
                                phrase.frequency + 1,
                                System.currentTimeMillis()
                            )
                        }
                        createSuccess.newInstance(unit)
                    }
                }

                else -> NOT_HANDLED
            } }
            if (handled === NOT_HANDLED) invocationHandler.invoke(proxy, method, args) else handled
        }
    }

    private fun createPhrasesRestServiceProxy(
        originalService: Any,
        createSuccess: Constructor<*>
    ): Any {
        val phraseModelConstructor = GrindrPlus.loadClass(phraseModel).constructors.first()
        val phraseResponseConstructor = findClass(phrasesResponse)
            .constructors.find { it.parameterTypes.size == 1 }

        val invocationHandler = Proxy.getInvocationHandler(originalService)
        return Proxy.newProxyInstance(
            originalService.javaClass.classLoader,
            arrayOf(findClass(phrasesRestService))
        ) { proxy, method, args ->
            val handled = handleLocally("phrases") { when {
                method.isGET("v3/me/prefs") -> {
                    logd("Intercepted GET v3/me/prefs - pulling from local database")
                    runBlocking {
                        val currentPhrases = getPhraseList()
                        logd("Loaded ${currentPhrases.size} local phrases")

                        val phrases = currentPhrases.associateWith { phrase ->
                            phraseModelConstructor?.newInstance(
                                phrase.phraseId.toString(), phrase.text, phrase.timestamp, phrase.frequency
                            )
                        }
                        val phrasesResponse = phraseResponseConstructor?.newInstance(phrases)
                        createSuccess.newInstance(phrasesResponse)
                    }
                }

                else -> NOT_HANDLED
            } }
            if (handled === NOT_HANDLED) invocationHandler.invoke(proxy, method, args) else handled
        }
    }

    /**
     * Runs the local (database) version of a call. Returns [NOT_HANDLED] when the call isn't one
     * of ours or the local version failed, so the proxy lets Grindr's own handler answer instead
     * of throwing into Grindr (Xposed reflection errors are `Error`s, hence `Throwable`).
     */
    private inline fun handleLocally(service: String, block: () -> Any?): Any? = try {
        block()
    } catch (t: Throwable) {
        loge("Local $service call failed, letting Grindr handle it: ${t.message}")
        NOT_HANDLED
    }

    private companion object {
        /** Marker: the proxy should pass the call to Grindr's own handler. */
        val NOT_HANDLED = Any()
    }

    private suspend fun getPhraseList(): List<SavedPhraseEntity> = withContext(Dispatchers.IO) {
        return@withContext GrindrPlus.database.savedPhraseDao().getPhraseList()
    }

    private suspend fun getPhrase(phraseId: Long): SavedPhraseEntity? = withContext(Dispatchers.IO) {
        return@withContext GrindrPlus.database.savedPhraseDao().getPhrase(phraseId)
    }

    private suspend fun getCurrentPhraseIndex(): Long = withContext(Dispatchers.IO) {
        return@withContext GrindrPlus.database.savedPhraseDao().getCurrentPhraseIndex() ?: 0L
    }

    private suspend fun addPhrase(phraseId: Long, text: String, frequency: Int, timestamp: Long) = withContext(Dispatchers.IO) {
        val phrase = SavedPhraseEntity(
            phraseId = phraseId,
            text = text,
            frequency = frequency,
            timestamp = timestamp
        )
        GrindrPlus.database.savedPhraseDao().upsertPhrase(phrase)
    }

    private suspend fun updatePhrase(phraseId: Long, text: String, frequency: Int, timestamp: Long) = withContext(Dispatchers.IO) {
        val phrase = SavedPhraseEntity(
            phraseId = phraseId,
            text = text,
            frequency = frequency,
            timestamp = timestamp
        )
        GrindrPlus.database.savedPhraseDao().upsertPhrase(phrase)
    }

    private suspend fun deletePhrase(phraseId: Long) = withContext(Dispatchers.IO) {
        GrindrPlus.database.savedPhraseDao().deletePhrase(phraseId)
    }
}