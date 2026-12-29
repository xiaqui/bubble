plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.xiaqui.bubble"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.xiaqui.bubble"
        minSdk = 23
        targetSdk = 35
        versionCode = 27
        versionName = "0.4.10"
    }
    buildTypes {
        getByName("debug") { applicationIdSuffix = ".debug" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    testImplementation("junit:junit:4.13.2")
}
