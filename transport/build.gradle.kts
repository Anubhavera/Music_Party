import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :transport — owns ALL networking: UDP sockets, startLocalOnlyHotspot, NsdManager.
// Exposes only the Transport interface; nothing above this layer imports a concrete
// transport (see .claude/rules/architecture.md). The wire protocol + codec are pure
// Kotlin (no Android) and round-trip unit-tested.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.musicparty.transport"
    compileSdk = 35

    defaultConfig {
        minSdk = 26 // required for startLocalOnlyHotspot
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":sync"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
