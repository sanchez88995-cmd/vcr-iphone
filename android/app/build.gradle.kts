plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "co.vcr.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "co.vcr.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
        manifestPlaceholders["appLabel"] = "VCR"
        // -PvcrPrueba=true : app aparte «VCR prueba» que se instala al lado de la VCR normal (no la reemplaza)
        if (project.hasProperty("vcrPrueba")) {
            applicationIdSuffix = ".prueba"
            versionNameSuffix = "-prueba"
            manifestPlaceholders["appLabel"] = "VCR prueba"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        noCompress += listOf("html", "vcrt")
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
