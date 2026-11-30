plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Chiave di firma segreta (mod. 35): solo per i push su main (e gli avvii manuali su main) il workflow
// decodifica il keystore dai Secrets in un file temporaneo e passa percorso, password e alias in queste
// variabili d'ambiente. Nessun segreto nel codice. Senza (build locali, altri branch, PR) la build release
// si firma con debug.keystore: build di prova, non pubblicabili.
val releaseKeystore: String? = System.getenv("USAGEAI_KEYSTORE_FILE")
    ?.takeIf { it.isNotBlank() && file(it).isFile && !System.getenv("USAGEAI_KEYSTORE_PASSWORD").isNullOrEmpty() &&
        !System.getenv("USAGEAI_KEY_ALIAS").isNullOrEmpty() }

android {
    namespace = "io.github.lorenzomp7.usageai"
    compileSdk = 35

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
        // Firma della build release, quella pubblicata: chiave segreta se c'è, altrimenti debug.keystore.
        create("usageai") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("USAGEAI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("USAGEAI_KEY_ALIAS")
                // Password della chiave: se non è data a parte è la stessa del keystore (come nei PKCS12).
                keyPassword = System.getenv("USAGEAI_KEY_PASSWORD")?.takeIf { it.isNotEmpty() }
                    ?: System.getenv("USAGEAI_KEYSTORE_PASSWORD")
            } else {
                storeFile = file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    // L'APK pubblicato è la build release: non debuggable, così con il debug USB non si leggono
    // impostazioni e credenziali. Stesso applicationId: si installa sopra le versioni precedenti.
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("usageai")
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
    testImplementation("junit:junit:4.13.2")
}
