plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pinchhome"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pinchhome"
        minSdk = 33
        targetSdk = 34
        versionCode = 6
        versionName = "2.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 方便直接安装测试：release 也使用 debug 签名
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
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
    compileOnly("de.robv.android.xposed:api:82")
    compileOnly(project(":hiddenapi"))
}
