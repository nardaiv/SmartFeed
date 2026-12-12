// AGP 9 compiles Kotlin itself ("built-in Kotlin"), so there is no org.jetbrains.kotlin.android plugin.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Android push (FCM) is optional: drop your Firebase project's google-services.json into app/ to turn it on.
// Without it the app builds and works the same, and remote alerts can use ntfy instead (devlog #40).
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Google sign-in (plan.md §16 N2): the *Web* OAuth client ID of your Google Cloud project. It is public, not a
// secret, but it is yours, so it is not committed. Set it with `-PgoogleWebClientId=...`, in
// ~/.gradle/gradle.properties, or as the GOOGLE_WEB_CLIENT_ID environment variable. Empty = the button is hidden.
val googleWebClientId: String = (findProperty("googleWebClientId") as String?) ?: System.getenv("GOOGLE_WEB_CLIENT_ID") ?: ""

android {
    namespace = "dev.petfeeder.app"
    // Android 17 QPR2 (API 37.2): current AndroidX (Compose 1.13) needs >= 37.1.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.petfeeder.app"
        minSdk = 26          // Android 8.0: BLE 2M PHY, notification channels
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // GitHub repo that publishes firmware releases (plan.md §6.7). Replace once the repo exists.
        buildConfigField("String", "OTA_REPO", "\"nardaiv/SmartFeed\"")
        // Default cloud instance (same placeholder as the firmware's DEFAULT_CLOUD_URL); users can type any self-hosted URL.
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "DEFAULT_CLOUD_URL", "\"https://cloud.petfeeder.example\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.all {
            // Same fixtures as the web app (docs/analytics.md): one source of truth for both clients.
            System.getenv("CLOUD_E2E_URL")?.let { url -> it.environment("CLOUD_E2E_URL", url) }
            it.systemProperty("fixtures.dir", rootProject.file("../../frontend/src/lib/__fixtures__").absolutePath)
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play)
    implementation(libs.googleid)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
