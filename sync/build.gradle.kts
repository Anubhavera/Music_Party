import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :sync — pure Kotlin clock-offset math. ZERO Android/IO dependencies so the
// offset estimator stays unit-testable with synthetic timestamps
// (see .claude/rules/architecture.md — module boundaries).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.truth)
}

// Target JVM 17 bytecode so Android modules (which compile against 17) can consume
// this module. Compiled with whatever JDK runs Gradle; no separate toolchain needed.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

tasks.withType<Test> {
    useJUnit()
}
