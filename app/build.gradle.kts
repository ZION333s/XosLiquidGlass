plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.xosliquid.glass"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.xosliquid.glass"
        minSdk = 33 // RuntimeShader
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    compileOnly("de.robv.android.xposed:api:82")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
}
