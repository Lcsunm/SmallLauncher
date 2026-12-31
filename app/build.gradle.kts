plugins {
    id("com.android.application")
}

android {
    namespace = "com.banafun.smalllauncher"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.banafun.smalllauncher"
        minSdk = 19
        targetSdk = 35
        versionCode = 7
        versionName = "1.2"
    }

    signingConfigs {
        create("release") {
            val keyStorePath = System.getenv("KEYSTORE")
            if (keyStorePath != null) {
                storeFile = file(keyStorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (System.getenv("KEYSTORE") != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
