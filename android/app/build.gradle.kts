plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// For debug builds. -Pbeside=engine makes one that stands beside the installed app instead of taking its place: its
// application id is app.darkslide.engine and its name on the launcher "Darkslide engine". -Pmodel=profile makes one
// that draws the films by their measured profiles from the start, as the debug command `model profile` does.
val beside = providers.gradleProperty("beside").orNull
val startModel = providers.gradleProperty("model").orNull ?: "hand"
require(beside == null || Regex("[a-z][a-z0-9_]*").matches(beside)) { "-Pbeside takes a word of small letters and digits" }
require(startModel == "hand" || startModel == "profile") { "-Pmodel is hand or profile" }

android {
    namespace = "app.darkslide"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.darkslide"
        minSdk = 34
        targetSdk = 36
        versionCode = 7
        versionName = "0.7"
        manifestPlaceholders["label"] = "@string/app_name"
        manifestPlaceholders["model"] = startModel
    }

    buildTypes {
        debug {
            if (beside != null) {
                applicationIdSuffix = ".$beside"
                manifestPlaceholders["label"] = "Darkslide $beside"
            }
        }
        // The compact build: optimised by R8, not debuggable. Signed with the debug key on purpose: only the same
        // signature installs over a debug-signed build and keeps its data. A build for publication needs its own key.
        release {
            isMinifyEnabled = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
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

    // Raises savedstate from the 1.3.2 that Compose asks for to 1.3.3, in both artifacts alike.
    constraints {
        implementation(libs.savedstate.compose)
        implementation(libs.savedstate.ktx)
    }

    testImplementation(libs.junit)
}
