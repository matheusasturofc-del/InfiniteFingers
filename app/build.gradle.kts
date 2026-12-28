plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.infinitefingers"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.infinitefingers"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "1.3"
        // -Pabi=x86_64 gera um APK para emulador.
        ndk { abiFilters += (findProperty("abi") as String? ?: "arm64-v8a,armeabi-v7a").split(",") }
    }

    signingConfigs {
        // Chave de testes versionada de propósito: todo APK gerado atualiza o anterior sem desinstalar.
        // Para publicar na Play Store, use uma chave própria fora do repositório.
        getByName("debug") {
            storeFile = file("testes.keystore")
            storePassword = "infinite"
            keyAlias = "infinitefingers"
            keyPassword = "infinite"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release { signingConfig = signingConfigs.getByName("debug") }
    }

    // Bibliotecas comprimidas: APK bem menor para baixar.
    packaging { jniLibs.useLegacyPackaging = true }

    buildFeatures { viewBinding = true; buildConfig = true }
    androidResources { noCompress += listOf("task", "tflite") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val camerax = "1.4.2"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.google.mediapipe:tasks-vision:0.10.35")
    testImplementation("junit:junit:4.13.2")
}
