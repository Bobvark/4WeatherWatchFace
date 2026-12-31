plugins {
    id("com.android.application")
}

android {
    namespace = "com.watchface.merrysky.wff"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.watchface.merrysky.wff"
        minSdk = 33
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}
