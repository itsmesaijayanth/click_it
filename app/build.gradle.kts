plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.fastaccept"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.example.fastaccept"
        minSdk = 26
        targetSdk = 36
        versionCode = 20
        versionName = "3.3.6"
    }
    val distributionStore = System.getenv("FASTACCEPT_KEYSTORE")
    if (distributionStore != null) {
        signingConfigs.create("distribution") {
            storeFile = file(distributionStore)
            storePassword = System.getenv("FASTACCEPT_STORE_PASSWORD") ?: error("Missing store password")
            keyAlias = System.getenv("FASTACCEPT_KEY_ALIAS") ?: error("Missing key alias")
            keyPassword = System.getenv("FASTACCEPT_KEY_PASSWORD") ?: error("Missing key password")
        }
    }
    buildTypes {
        create("performance") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName(if (distributionStore != null) "distribution" else "debug")
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
}
