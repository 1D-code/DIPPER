plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.dipperproxy"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.dipperproxy"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "1.5"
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
    // The Go proxy you built with gomobile. Copy proxy.aar into app/libs/.
    implementation(files("libs/proxy.aar"))
}
