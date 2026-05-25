import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :audio — host decode→PCM→chunk and client jitter-buffer→scheduled render
// (+ drift correction). Depends on :sync for time and :transport for IO via the
// Transport interface (see .claude/rules/architecture.md). Pure DSP/buffer logic
// is kept Android-free and unit-tested.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.musicparty.audio"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    implementation(project(":transport"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    // Host decode→PCM uses the platform MediaExtractor + MediaCodec (no extra dep);
    // it decodes to raw PCM without driving a playback clock, which suits our
    // "we schedule rendering ourselves" model better than ExoPlayer's audio sink.

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
