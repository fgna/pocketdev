plugins {
    id("com.android.application")
}

android {
    namespace = "de.fgna.pocketdev.delivery"
    compileSdk = COMPILE_SDK

    defaultConfig {
        applicationId = "de.fgna.pocketdev.delivery"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1"
    }

    signingConfigs {
        create("delivery") {
            storeFile = file(System.getenv("HOME") + "/delivery-test.jks")
            storePassword = "android"
            keyAlias = "delivery"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("delivery")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
