plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.home.rem.jarvis.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.home.rem.jarvis.tv"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.3.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/src/main/kotlin"))
}
