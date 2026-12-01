plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.lorenzomp7.usageai"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lorenzomp7.usageai"
        minSdk = 29
        targetSdk = 35
        // Su GitHub Actions cresce a ogni build (serve all'aggiornamento dall'app, mod. 35): il workflow
        // imposta USAGEAI_VERSION_CODE = 1000 + numero della build. In locale resta 7.
        versionCode = System.getenv("USAGEAI_VERSION_CODE")?.toIntOrNull() ?: 7
        versionName = "2.5"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // L'APK pubblicato è la build release: non debuggable, così con il debug USB non si leggono
    // impostazioni e credenziali. Stesso applicationId: si installa sopra le versioni precedenti.
    // Gradle la produce senza firma: la firma il workflow con apksigner (chiave segreta solo nel job
    // «firma-pubblica» su main, debug.keystore per le build di prova). Nessun segreto passa da Gradle.
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
        }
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
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")   // mod. 30: dati all'orologio
    testImplementation("junit:junit:4.13.2")
}
