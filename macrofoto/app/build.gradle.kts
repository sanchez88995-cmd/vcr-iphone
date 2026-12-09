plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "co.macro.foto"
    compileSdk = 35

    defaultConfig {
        applicationId = "co.macro.foto"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    // firma fija: así cada versión nueva se instala ENCIMA de la anterior sin desinstalar (no se pierde nada)
    signingConfigs {
        create("fija") {
            storeFile = rootProject.file("firma/macrofoto.jks")
            storePassword = "macrofoto2026"
            keyAlias = "macrofoto"
            keyPassword = "macrofoto2026"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("fija") }
        debug { signingConfig = signingConfigs.getByName("fija") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val cam = "1.4.1"
    implementation("androidx.camera:camera-core:$cam")
    implementation("androidx.camera:camera-camera2:$cam")
    implementation("androidx.camera:camera-lifecycle:$cam")
    implementation("androidx.camera:camera-view:$cam")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
}
