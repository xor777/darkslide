// kotlin-reflect 2.3.21 is not in the offline cache; 2.3.0 is, and the plugins only need it at build time.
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
