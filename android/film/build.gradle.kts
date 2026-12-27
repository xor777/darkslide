plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.darkslide.film"
    compileSdk = 36

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
}

// The unit tests read the assets from their folder and hold them against the files of the mockup they were generated from:
// a change in either has to run them again.
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets").withPropertyName("assets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(listOf("engine.js", "films.js", "scenes.js", "spectral.js", "profiles.js").map { rootDir.resolve("../prototype/js/$it") })
        .withPropertyName("mockup").withPathSensitivity(PathSensitivity.NONE)
}
