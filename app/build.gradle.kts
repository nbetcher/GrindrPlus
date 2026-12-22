import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import java.awt.GraphicsEnvironment
import java.awt.GridLayout
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.security.KeyStore
import java.util.Properties
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.SwingUtilities

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.jetbrainsKotlinAndroid)
    alias(libs.plugins.googleKsp)
    alias(libs.plugins.compose.compiler)
}

// ---- Release signing --------------------------------------------------------------------
// Where the passwords come from, first match wins:
//  1. Environment variables, set for one build by tools/build-release.ps1 or .sh:
//     RELEASE_KEYSTORE_FILE, RELEASE_KEYSTORE_PASSWORD, RELEASE_KEYSTORE_ALIAS, RELEASE_KEY_PASSWORD.
//  2. A password window, when local.properties (never committed) names a keystore with
//     release.keystore.file=... (and optionally release.keystore.alias=..., default key0)
//     and a release build was asked for. Passwords are checked against the keystore before
//     the build goes on, and are never written anywhere.
// Otherwise (other machines, debug builds) release builds keep the debug signature, with a
// warning. The "Build the app" workflow uses way 1.

data class ReleaseSigning(
    val file: File,
    val alias: String,
    val storePassword: String,
    val keyPassword: String
)

val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

val releaseSigning: ReleaseSigning? = resolveReleaseSigning()

fun resolveReleaseSigning(): ReleaseSigning? {
    val alias = System.getenv("RELEASE_KEYSTORE_ALIAS")?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty("release.keystore.alias")?.trim()?.takeIf { it.isNotEmpty() }
        ?: "key0"

    val envFile = System.getenv("RELEASE_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    val envPassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")?.takeIf { it.isNotEmpty() }
    if (envFile != null && envPassword != null) {
        val keystore = file(envFile)
        if (!keystore.isFile) throw GradleException("Release keystore not found: $keystore")
        val keyPassword = System.getenv("RELEASE_KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: envPassword
        return ReleaseSigning(keystore, alias, envPassword, keyPassword)
    }

    // A missing secret arrives as an empty text; don't quietly sign with the debug key then.
    if (envFile != null && releaseBuildRequested()) {
        throw GradleException("RELEASE_KEYSTORE_FILE is set but RELEASE_KEYSTORE_PASSWORD is empty, so the release can't be signed.")
    }

    val configured = localProperties.getProperty("release.keystore.file")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    if (!System.getenv("CI").isNullOrEmpty()) return null
    if (!releaseBuildRequested()) return null

    val keystore = file(configured)
    if (!keystore.isFile) {
        throw GradleException("Release keystore not found: $keystore (release.keystore.file in local.properties)")
    }
    return askForReleasePasswords(keystore, alias)
}

/**
 * True when the tasks asked for build this app's release: assembleRelease, bundleRelease, build...
 * It goes by the name as typed, so a short form (`aR`) is missed; the check below catches those.
 */
fun releaseBuildRequested(): Boolean = gradle.startParameter.taskNames.any { requested ->
    val module = requested.substringBeforeLast(':', "").removePrefix(":")
    val task = requested.substringAfterLast(':')
    (module.isEmpty() || module == "app") &&
        Regex("build|assemble|bundle|(assemble|bundle|package|install)Release", RegexOption.IGNORE_CASE).matches(task)
}

// A release that is about to be built without the release key: stop when that is a mistake, else say so.
gradle.taskGraph.whenReady {
    if (releaseSigning == null && (hasTask(":app:packageRelease") || hasTask(":app:signReleaseBundle"))) {
        val configured = !localProperties.getProperty("release.keystore.file").isNullOrBlank()
        if (configured && System.getenv("CI").isNullOrEmpty()) {
            throw GradleException("This builds a release, but its password was not asked for. Use the full name: assembleRelease.")
        }
        logger.warn("This release APK is signed with the debug key; phones with the real build can't update to it.")
    }
}

fun askForReleasePasswords(keystore: File, alias: String): ReleaseSigning {
    // Gradle can start its worker JVM without a screen; ask for one before AWT starts.
    System.setProperty("java.awt.headless", "false")
    if (GraphicsEnvironment.isHeadless()) {
        throw GradleException(
            "There's no screen for the signing password window. " +
                "Run tools/build-release.ps1 or tools/build-release.sh instead."
        )
    }

    var note = "Signing with key \"$alias\" from ${keystore.name}."
    repeat(3) {
        val storeField = JPasswordField(24)
        val keyField = JPasswordField(24)
        var answer: Any? = null

        SwingUtilities.invokeAndWait {
            val panel = JPanel(GridLayout(0, 1, 0, 4)).apply {
                add(JLabel(note))
                add(JLabel("Keystore password"))
                add(storeField)
                add(JLabel("Key password (leave empty if it's the same)"))
                add(keyField)
            }
            val pane = JOptionPane(panel, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION)
            val dialog = pane.createDialog("Sign GrindrPlus release")
            dialog.isAlwaysOnTop = true
            dialog.addWindowListener(object : WindowAdapter() {
                override fun windowOpened(e: WindowEvent) {
                    storeField.requestFocusInWindow()
                }
            })
            storeField.addActionListener { keyField.requestFocusInWindow() }
            keyField.addActionListener { pane.value = JOptionPane.OK_OPTION }
            dialog.isVisible = true
            answer = pane.value
            dialog.dispose()
        }

        if (answer != JOptionPane.OK_OPTION) throw GradleException("Release signing cancelled.")

        val storePassword = storeField.password
        val keyPassword = keyField.password.takeIf { it.isNotEmpty() } ?: storePassword
        val problem = checkKeystorePasswords(keystore, alias, storePassword, keyPassword)
        if (problem == null) {
            return ReleaseSigning(keystore, alias, String(storePassword), String(keyPassword))
        }
        note = "$problem Try again."
    }
    throw GradleException("Release signing: the password was wrong 3 times.")
}

/** Null when the passwords open the keystore and the key; otherwise what's wrong. */
fun checkKeystorePasswords(file: File, alias: String, storePassword: CharArray, keyPassword: CharArray): String? {
    val keyStore = listOf("JKS", "PKCS12").firstNotNullOfOrNull { type ->
        try {
            KeyStore.getInstance(type).apply { file.inputStream().use { load(it, storePassword) } }
        } catch (_: Exception) {
            null
        }
    } ?: return "Wrong keystore password."
    if (!keyStore.containsAlias(alias)) return "The keystore has no key named \"$alias\"."
    return try {
        keyStore.getKey(alias, keyPassword)
        null
    } catch (_: Exception) {
        "Wrong key password."
    }
}

// ---- Download-list signing key ----------------------------------------------------------
// The manager checks the server's index.json against this Ed25519 public key. Only the
// base64 body of the committed PEM is passed on; the app checks it is a real Ed25519 key.
// A missing file or a placeholder gives a build that refuses every version list.
fun indexSigningKeyBody(): String {
    val pem = rootProject.file("tools/release/index-signing.pub.pem")
    if (!pem.isFile) return ""
    val body = Regex("-----BEGIN PUBLIC KEY-----(.*?)-----END PUBLIC KEY-----", RegexOption.DOT_MATCHES_ALL)
        .find(pem.readText(Charsets.UTF_8))?.groupValues?.get(1) ?: return ""
    return body.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' }
}

// Room writes the database's layout here for every version; commit those files, so a later change can be checked.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

android {
    namespace = "com.grindrplus"
    compileSdk = 35

    defaultConfig {
        val gitCommitHash = getGitCommitHash() ?: "unknown"

        applicationId = "com.grindrplus"
        minSdk = 26
        targetSdk = 34
        versionCode = 510
        versionName = "5.1.0_$gitCommitHash"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField("String", "INDEX_SIGNING_KEY", "\"${indexSigningKeyBody()}\"")
    }

    buildFeatures {
        buildConfig = true
        aidl = true
        compose = true
    }

    signingConfigs {
        releaseSigning?.let { signing ->
            create("release") {
                storeFile = signing.file
                storePassword = signing.storePassword
                keyAlias = signing.alias
                keyPassword = signing.keyPassword
            }
        }
    }

    buildTypes {
        release {
            // No R8: the mod's classes are found and called by reflection from inside Grindr (Xposed/LSPatch), so
            // shrinking or renaming them would break it. The optimizations below are the ones that need no R8.
            isMinifyEnabled = false
            isDebuggable = false
            isJniDebuggable = false
            isCrunchPngs = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName(if (releaseSigning != null) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // Prebuilt libraries from AndroidX (graphics path, DataStore) and the zip library come already stripped;
            // without this, builds on machines with no NDK (CI) warn that they can't strip them again.
            keepDebugSymbols += setOf("**/libandroidx.graphics.path.so", "**/libdatastore_shared_counter.so", "**/libziprs.so")
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Build-tool leftovers nothing reads at run time (R8 would drop them too).
            excludes += "/META-INF/*.version"
            excludes += "/META-INF/*.kotlin_builtins"
            excludes += "DebugProbesKt.bin"
            excludes += "kotlin-tooling-metadata.json"
        }
    }

    // Not a Play Store app: leave out Google's encrypted dependency list.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    applicationVariants.configureEach {
        outputs.configureEach {
            val sanitizedVersionName = versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('_')
            (this as BaseVariantOutputImpl).outputFileName =
                "GPlus_v${sanitizedVersionName}-${name}.apk"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.material)
    implementation(libs.square.okhttp)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.runtime.android)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)
    compileOnly(fileTree("libs") { include("*.jar") })
    // Built by .github/workflows/build-lspatch.yml, then com/google/common/util/concurrent/ListenableFuture.class and
    // com/google/errorprone/annotations/ taken out (other libraries bring them). The .so files in
    // src/main/assets/lspatch come from the same jar: replace them together.
    implementation(fileTree("libs") { include("lspatch.jar") })

    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)

    implementation(libs.androidx.material3)

    implementation(libs.androidx.ui.tooling.preview)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.material.icons.core)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.compose.markdown)
    implementation(libs.timber)
    implementation(libs.fetch2)
    implementation(libs.fetch2okhttp)
    implementation(libs.zip.android) {
        artifact {
            type = "aar"
        }
    }
    implementation(libs.zipalign.java)
    implementation(libs.coil.gif)
    implementation(libs.arsclib)
    compileOnly(libs.bcprov.jdk18on)
    // Shared APK facts (Grindr's certificate, version, splits). apksig is
    // already inside lspatch.jar, so the library's own copy is left out.
    implementation(project(":tools:common")) {
        exclude(group = "com.android.tools.build", module = "apksig")
    }

    testImplementation(testFixtures(project(":tools:common")))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")
}

fun getGitCommitHash(): String? {
    return try {
        val isGitRepo = providers.exec {
            commandLine("git", "rev-parse", "--is-inside-work-tree")
            isIgnoreExitValue = true
        }.result.get().exitValue == 0

        if (isGitRepo) {
            providers.exec {
                commandLine("git", "rev-parse", "--short", "HEAD")
            }.standardOutput.asText.get().trim()
        } else {
            null
        }
    } catch (e: Exception) {
        null
    }
}

tasks.register("printVersionInfo") {
    doLast {
        val versionName = android.defaultConfig.versionName
        println("VERSION_INFO: GrindrPlus v$versionName")
    }
}

// Release only: drop Kotlin's run-time null checks on parameters, calls and receivers (smaller, faster code; the
// checks only turn a null into an earlier error, and every hook already catches its errors). Debug builds and the
// unit tests keep them.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name.contains("Release")) {
        compilerOptions.freeCompilerArgs.addAll(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions",
        )
    }
}
