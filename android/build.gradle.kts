// Holds kotlin-reflect, a build-time dependency of the Android plugin (which asks for 2.2.10), at 2.3.0;
// the Kotlin plugin would raise it to 2.3.21.
buildscript {
    configurations.classpath {
        resolutionStrategy.force("org.jetbrains.kotlin:kotlin-reflect:2.3.0")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}
