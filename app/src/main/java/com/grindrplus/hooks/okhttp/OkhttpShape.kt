package com.grindrplus.hooks.okhttp

import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * The parts of Grindr's okhttp needed to read a response body and hand back a response with a new body, found
 * by shape, not by name (on 26.28.0 okhttp's accessor methods were renamed or removed). Everything is found once,
 * in [of]; if anything doesn't look exactly as expected, [of] returns null and nothing is used.
 *
 * Plain Java reflection only, so it can be tested without the phone.
 */
class OkhttpShape private constructor(
    private val bodyField: Field,
    private val newBuilder: Method,
    private val builderBodyField: Field,
    private val build: Method,
    private val create: Method,
    private val contentType: Method,
    private val string: Method,
) {
    companion object {
        /**
         * The shape of [responseClass] / [bodyClass], or null unless all of these hold:
         * - exactly one instance field of the response has the body type;
         * - exactly one public no-input method of the response returns a builder type that has exactly one
         *   settable (non-final) instance field of the body type and exactly one no-input method returning
         *   the response type;
         * - the body type has `contentType()`, `string()` and exactly one static `create(String, X)` where X is
         *   what `contentType()` returns.
         * Never throws.
         */
        fun of(responseClass: Class<*>, bodyClass: Class<*>): OkhttpShape? = try {
            find(responseClass, bodyClass)
        } catch (t: Throwable) {
            null
        }

        private fun find(responseClass: Class<*>, bodyClass: Class<*>): OkhttpShape? {
            val bodyField = instanceFields(responseClass).filter { it.type == bodyClass }.singleOrNull() ?: return null

            val builderChoices = responseClass.declaredMethods.mapNotNull { method ->
                if (!Modifier.isPublic(method.modifiers) || Modifier.isStatic(method.modifiers)) return@mapNotNull null
                if (method.isBridge || method.isSynthetic || method.parameterTypes.isNotEmpty()) return@mapNotNull null
                val builderClass = method.returnType
                if (builderClass.isPrimitive || builderClass.isArray) return@mapNotNull null
                val field = instanceFields(builderClass)
                    .filter { !Modifier.isFinal(it.modifiers) && bodyClass.isAssignableFrom(it.type) }
                    .singleOrNull() ?: return@mapNotNull null
                val build = builderClass.declaredMethods
                    .filter {
                        !Modifier.isStatic(it.modifiers) && !it.isBridge && it.parameterTypes.isEmpty() &&
                            it.returnType == responseClass
                    }
                    .singleOrNull() ?: return@mapNotNull null
                Triple(method, field, build)
            }
            val (newBuilder, builderBodyField, build) = builderChoices.singleOrNull() ?: return null

            val contentType = bodyClass.methods
                .filter { it.name == "contentType" && it.parameterTypes.isEmpty() && !Modifier.isStatic(it.modifiers) }
                .singleOrNull() ?: return null
            val mediaTypeClass = contentType.returnType
            if (mediaTypeClass.isPrimitive) return null
            val string = bodyClass.methods
                .filter {
                    it.name == "string" && it.parameterTypes.isEmpty() && !Modifier.isStatic(it.modifiers) &&
                        it.returnType == String::class.java
                }
                .singleOrNull() ?: return null
            val create = bodyClass.declaredMethods
                .filter {
                    it.name == "create" && Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.contentEquals(arrayOf(String::class.java, mediaTypeClass)) &&
                        bodyClass.isAssignableFrom(it.returnType)
                }
                .singleOrNull() ?: return null

            listOf(bodyField, builderBodyField).forEach { it.isAccessible = true }
            listOf(newBuilder, build, create, contentType, string).forEach { it.isAccessible = true }
            return OkhttpShape(bodyField, newBuilder, builderBodyField, build, create, contentType, string)
        }

        /** Every non-static field declared by [cls] and its parents (not [Any]). */
        private fun instanceFields(cls: Class<*>): List<Field> =
            generateSequence(cls) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) }
                .toList()
    }

    /** The response's body, or null when it has none. */
    fun body(response: Any): Any? = bodyField.get(response)

    /** A new response like [response] but with [newBody]. */
    fun withBody(response: Any, newBody: Any): Any {
        val builder = call(newBuilder, response) ?: throw IllegalStateException("No response builder")
        builderBodyField.set(builder, newBody)
        return call(build, builder) ?: throw IllegalStateException("The response builder gave nothing")
    }

    /** A new body holding [text] with the given content type (null is allowed). */
    fun newBody(text: String, contentType: Any?): Any =
        call(create, null, text, contentType) ?: throw IllegalStateException("No new response body")

    fun contentType(body: Any): Any? = call(contentType, body)

    fun string(body: Any): String = call(string, body) as? String ?: ""

    /** Calls [method], passing on the method's own error instead of the reflection wrapper. */
    private fun call(method: Method, target: Any?, vararg args: Any?): Any? = try {
        method.invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.targetException ?: e
    }
}
