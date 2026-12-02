plugins {
    id("com.android.library")
}

// 仅用于编译期的隐藏 API 存根，运行时由系统 framework 提供真实实现，不会打包进 APK。
android {
    namespace = "com.pinchhome.hiddenapi"
    compileSdk = 34
    defaultConfig {
        minSdk = 33
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
