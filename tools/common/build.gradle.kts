plugins {
    alias(libs.plugins.kotlinJvm)
    `java-library`
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(libs.apksig)
    api(libs.arsclib)

    testFixturesApi(libs.bcpkix)
    testFixturesApi(libs.junit)

    testImplementation(libs.junit)
}
