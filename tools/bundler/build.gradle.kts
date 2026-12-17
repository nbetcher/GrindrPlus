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
    applicationName = "bundler"
    mainClass.set("com.grindrplus.tools.bundler.MainKt")
}

dependencies {
    implementation(project(":tools:common"))
    implementation(libs.json)
    implementation(libs.sshj)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":tools:common")))
}
