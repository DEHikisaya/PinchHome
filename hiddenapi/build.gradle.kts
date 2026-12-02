plugins {
    id("com.android.library")
}

android {
    namespace = "com.pinchhome.hiddenapi"
    compileSdk = 34
    defaultConfig {
        minSdk = 31
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
