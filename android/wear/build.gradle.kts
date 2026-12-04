// Mod. 30: app dell'orologio (Wear OS) con il riquadro e la complicazione «UsageAI». Riceve i dati dal telefono con la Data Layer,
// che vuole lo stesso applicationId e la stessa firma dell'app del telefono: la firma la mette il workflow con la
// stessa chiave (debug.keystore per le prove, la chiave segreta su main). Nessuna credenziale, nessuna rete.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.lorenzomp7.usageai.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lorenzomp7.usageai"   // uguale al telefono: lo vuole la Data Layer
        minSdk = 30        // Wear OS 3
        targetSdk = 35
        // Sempre 1, apposta: l'APK dell'orologio ha lo stesso applicationId del telefono, e se lo si apre per errore
        // sul telefono Android lo rifiuta come versione più vecchia invece di sostituire l'app del telefono.
        // Sull'orologio si reinstalla sopra la stessa versione senza problemi (adb install -r).
        versionCode = 1
        versionName = "2.5"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../app/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("release") {
            // Niente R8 sull'orologio: Tiles, ProtoLayout e Play Services non si possono provare qui su un orologio vero.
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
    // Versioni del 2024, compatibili con Kotlin 2.0.21 e AGP 8.9.1 (D19): Tiles 1.6 / ProtoLayout 1.4 solo
    // insieme a un Kotlin più nuovo. Con un errore di metadati Kotlin in CI si scende di una versione.
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-expression:1.2.1")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // Sesta tornata (D32): complicazione sul quadrante. 1.2.1 (24/01/2024) è compilata con Kotlin 1.x, quindi va con
    // Kotlin 2.0.21 e AGP 8.9.1; la 1.3.0 vuole KGP 2.0 o più recente e non serve.
    implementation("androidx.wear.watchface:watchface-complications-data-source:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}
