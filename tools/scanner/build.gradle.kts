plugins {
    alias(libs.plugins.kotlinJvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

application {
    applicationName = "scanner"
    mainClass.set("com.grindrplus.tools.scanner.MainKt")
}

dependencies {
    implementation(project(":tools:common"))
    implementation(libs.json)
    implementation(libs.dexlib2)
    testImplementation(libs.smali)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":tools:common")))
}

// The 26.0.1 baseline test indexes a full Grindr bundle.
tasks.test { maxHeapSize = "4g" }
