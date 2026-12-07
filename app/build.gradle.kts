import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Ключ подписи не хранится в репозитории. Путь и пароли берутся из keystore.properties
// (в .gitignore) или переменных окружения SIGNING_STORE_FILE / SIGNING_STORE_PASSWORD /
// SIGNING_KEY_ALIAS / SIGNING_KEY_PASSWORD. Без них используется стандартный debug-ключ Android SDK.
val signProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signValue(key: String, env: String): String? = signProps.getProperty(key) ?: System.getenv(env)
val storePath = signValue("storeFile", "SIGNING_STORE_FILE")

android {
    namespace = "ru.vacancyfinder.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.vacancyfinder.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    signingConfigs {
        if (storePath != null) create("app") {
            storeFile = file(storePath)
            storePassword = signValue("storePassword", "SIGNING_STORE_PASSWORD")
            keyAlias = signValue("keyAlias", "SIGNING_KEY_ALIAS")
            keyPassword = signValue("keyPassword", "SIGNING_KEY_PASSWORD")
        }
    }
    buildTypes {
        val cfg = if (storePath != null) signingConfigs.getByName("app") else signingConfigs.getByName("debug")
        debug { signingConfig = cfg }
        release {
            isMinifyEnabled = false
            // Ключ из keystore.properties (вне репозитория).
            signingConfig = cfg
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jsoup:jsoup:1.18.1")
    implementation("androidx.core:core:1.13.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
}
