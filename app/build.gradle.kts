plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.esempio.registratore"
    compileSdk = 35

    defaultConfig {
        // The public package (the GitHub username, with "_" instead of "-", not allowed in package names).
        // It's here, as the first applicationId in the file, because stores like Orion Store
        // read the first one they find; the personale flavor below overrides it.
        applicationId = "io.github.ilka_ctrl.cera"
        minSdk = 33 // needed to pass audio to the service and for long sessions
        targetSdk = 35
        versionCode = 52
        versionName = "1.42"

        // Only the architecture of modern phones (all Pixels): the app is much smaller.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Two versions from the same code (in Android Studio: Build › Select Build Variant):
    // - personale: the usual one (same package, so same data), with the link to the Agenda
    //   (the extra code lives in src/personale/, which must not be published);
    // - pubblica: the GitHub one, with another package name and without the Agenda.
    flavorDimensions += "versione"
    productFlavors {
        create("personale") {
            dimension = "versione"
            applicationId = "it.esempio.registratore"
        }
        create("pubblica") {
            dimension = "versione"
            // Uses the applicationId of defaultConfig: io.github.ilka_ctrl.cera
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    // The voice model must not be compressed: it loads faster.
    androidResources {
        noCompress += "onnx"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // Tablets and unfolded foldables: recordings list and detail side by side (Activity embedding).
    implementation("androidx.window:window:1.3.0")

    // sherpa-onnx library (to tell speakers apart): any .aar file placed in app/libs.
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
}
