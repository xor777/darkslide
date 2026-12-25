plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "app.darkslide"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.darkslide"
        minSdk = 34
        targetSdk = 36
        versionCode = 3
        versionName = "0.3"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = false
    }
}

dependencies {
    implementation(project(":film"))
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.exifinterface)

    // activity 1.13.0 asks for savedstate 1.3.2; the offline cache holds 1.3.3 complete
    constraints {
        implementation(libs.savedstate.compose)
        implementation(libs.savedstate.ktx)
    }

    testImplementation(libs.junit)
}
