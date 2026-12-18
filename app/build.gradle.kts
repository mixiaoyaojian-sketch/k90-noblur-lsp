plugins {
    id("com.android.application")
}

android {
    namespace = "com.k90.noblur"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.k90.noblur"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "1.11"
    }

    signingConfigs {
        create("stable") {
            storeFile = rootProject.file("keystore.jks")
            storePassword = "k90noblur123"
            keyAlias = "k90noblur"
            keyPassword = "k90noblur123"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("stable")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly("de.robv.android.xposed:api:82")
}
