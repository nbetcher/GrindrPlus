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
    // sshj logs through SLF4J; the no-op provider keeps output to one plain line
    // and never prints host names. BouncyCastle covers every SSH key type.
    runtimeOnly(libs.slf4j.nop)
    runtimeOnly(libs.bcprov.jdk18on)

    testImplementation(libs.junit)
    testImplementation(testFixtures(project(":tools:common")))
}
