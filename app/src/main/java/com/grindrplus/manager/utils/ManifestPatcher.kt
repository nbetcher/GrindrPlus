package com.grindrplus.manager.utils

import com.grindrplus.core.Constants.GRINDR_PACKAGE_NAME
import pxb.android.axml.AxmlReader
import pxb.android.axml.AxmlVisitor
import pxb.android.axml.AxmlWriter
import pxb.android.axml.NodeVisitor

// Taken by https://github.com/revenge-mod/revenge-manager/blob/main/app/src/main/java/app/revenge/manager/installer/util/ManifestPatcher.kt
object ManifestPatcher {
    private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    private const val DEBUGGABLE = "debuggable"
    private const val LABEL = "label"
    private const val PACKAGE = "package"
    private const val COMPILE_SDK_VERSION = "compileSdkVersion"
    private const val COMPILE_SDK_VERSION_CODENAME = "compileSdkVersionCodename"
    private const val DRNE_PERMISSION = "DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    private const val GRINDR_DRNE_PERMISSION = "$GRINDR_PACKAGE_NAME.$DRNE_PERMISSION"

    fun patchManifest(
        manifestBytes: ByteArray,
        packageName: String,
        appName: String,
        debuggable: Boolean,
    ): ByteArray {
        val reader = AxmlReader(manifestBytes)
        val writer = AxmlWriter()

        reader.accept(object : AxmlVisitor(writer) {
            override fun child(ns: String?, name: String?) =
                object : ReplaceAttrsVisitor(
                    super.child(ns, name),
                    mapOf(
                        PACKAGE to packageName,
                        COMPILE_SDK_VERSION to 23,
                        COMPILE_SDK_VERSION_CODENAME to "6.0-2438415"
                    )
                ) {
                    override fun child(ns: String?, name: String): NodeVisitor {
                        val nv = super.child(ns, name)

                        return when (name) {
                            "permission" -> object : NodeVisitor(nv) {
                                override fun attr(
                                    ns: String?,
                                    name: String?,
                                    resourceId: Int,
                                    type: Int,
                                    value: Any?,
                                ) {
                                    if (name == "name" && value == GRINDR_DRNE_PERMISSION) {
                                        super.attr(
                                            ns,
                                            name,
                                            resourceId,
                                            type,
                                            "$packageName.$DRNE_PERMISSION"
                                        )
                                    } else if (name == "name" && value == GRINDR_PACKAGE_NAME) {
                                        super.attr(
                                            ns,
                                            name,
                                            resourceId,
                                            type,
                                            packageName
                                        )
                                    } else {
                                        super.attr(ns, name, resourceId, type, value)
                                    }
                                }
                            }

                            "uses-permission" -> object : NodeVisitor(nv) {
                                override fun attr(
                                    ns: String?,
                                    name: String?,
                                    resourceId: Int,
                                    type: Int,
                                    value: Any?,
                                ) {
                                    if (name == "name" && value == GRINDR_DRNE_PERMISSION) {
                                        super.attr(
                                            ns,
                                            name,
                                            resourceId,
                                            type,
                                            "$packageName.$DRNE_PERMISSION"
                                        )
                                    }

                                    if (name == "name" && value == GRINDR_PACKAGE_NAME) {
                                        super.attr(
                                            ns,
                                            name,
                                            resourceId,
                                            type,
                                            packageName
                                        )
                                    }

                                    if (name != "maxSdkVersion") {
                                        super.attr(ns, name, resourceId, type, value)
                                    }
                                }
                            }

                            "application" -> object : ReplaceAttrsVisitor(
                                nv,
                                mapOf(
                                    LABEL to appName,
                                    DEBUGGABLE to debuggable
                                )
                            ) {
                                private var addDebuggable = debuggable

                                // Grindr's own label, as the manifest has it (a reference to a text).
                                private var appLabelType = 0
                                private var appLabel: Any? = null

                                override fun attr(
                                    ns: String?,
                                    name: String,
                                    resourceId: Int,
                                    type: Int,
                                    value: Any?,
                                ) {
                                    if (name == LABEL) {
                                        appLabelType = type
                                        appLabel = value
                                    }
                                    super.attr(ns, name, resourceId, type, value)
                                    if (name == DEBUGGABLE) addDebuggable = false
                                }

                                override fun child(ns: String?, name: String): NodeVisitor {
                                    val visitor = super.child(ns, name)

                                    return when (name) {
                                        "activity-alias" -> object : NodeVisitor(visitor) {
                                            override fun attr(
                                                ns: String?,
                                                name: String?,
                                                resourceId: Int,
                                                type: Int,
                                                value: Any?,
                                            ) {
                                                // The other labels belong to the discreet icons
                                                // (Calculator, Camera...) and must stay.
                                                if (name == LABEL && type == appLabelType && value == appLabel) {
                                                    super.attr(ns, name, resourceId, TYPE_STRING, appName)
                                                } else {
                                                    super.attr(ns, name, resourceId, type, value)
                                                }
                                            }
                                        }

                                        "provider" -> object : NodeVisitor(visitor) {
                                            override fun attr(
                                                ns: String?,
                                                name: String,
                                                resourceId: Int,
                                                type: Int,
                                                value: Any?,
                                            ) {
                                                super.attr(
                                                    ns,
                                                    name,
                                                    resourceId,
                                                    type,
                                                    if (name == "authorities") {
                                                        (value as String).replace(
                                                            GRINDR_PACKAGE_NAME,
                                                            packageName
                                                        )
                                                    } else {
                                                        value
                                                    }
                                                )
                                            }
                                        }

                                        else -> visitor
                                    }
                                }

                                override fun end() {
                                    if (addDebuggable) super.attr(
                                        ANDROID_NAMESPACE,
                                        DEBUGGABLE,
                                        android.R.attr.debuggable,
                                        TYPE_INT_BOOLEAN,
                                        1
                                    )
                                    super.end()
                                }
                            }

                            else -> nv
                        }
                    }
                }
        })

        return writer.toByteArray()
    }

    fun renamePackage(
        manifestBytes: ByteArray,
        packageName: String,
    ): ByteArray {
        val reader = AxmlReader(manifestBytes)
        val writer = AxmlWriter()

        reader.accept(
            object : AxmlVisitor(writer) {
                override fun child(ns: String?, name: String?): NodeVisitor {
                    val nv = super.child(ns, name)

                    if (name == "manifest") {
                        return ReplaceAttrsVisitor(nv, mapOf("package" to packageName))
                    }

                    return nv
                }
            }
        )

        return writer.toByteArray()
    }

    private open class ReplaceAttrsVisitor(
        nv: NodeVisitor,
        private val attrs: Map<String, Any>,
    ) : NodeVisitor(nv) {
        override fun attr(ns: String?, name: String, resourceId: Int, type: Int, value: Any?) {
            val replace = attrs.containsKey(name)
            val newValue = attrs[name]

            super.attr(
                ns,
                name,
                resourceId,
                if (newValue is String) TYPE_STRING else type,
                if (replace) newValue else value
            )
        }
    }
}