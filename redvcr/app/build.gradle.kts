plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "co.redvcr.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "co.redvcr.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 27
        versionName = "7.0.1"
    }
    // firma fija: cada versión nueva se instala ENCIMA de la anterior (no se pierden los trafos guardados)
    signingConfigs {
        create("fija") {
            storeFile = rootProject.file("firma/redvcr.jks")
            storePassword = "macrofoto2026"
            keyAlias = "macrofoto"
            keyPassword = "macrofoto2026"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("fija") }
        debug { signingConfig = signingConfigs.getByName("fija") }
    }
    // el catastro ya viene comprimido: no volver a comprimirlo
    androidResources { noCompress += listOf("vcrt") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
}
