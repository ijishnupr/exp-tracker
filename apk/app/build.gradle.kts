import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Everything configurable comes from (first match wins) an environment
// variable, a -P Gradle property, or apk/keystore.properties. CI uses the
// environment; a local build can use the properties file.
val localProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun setting(name: String, default: String = ""): String =
    System.getenv(name)
        ?: (project.findProperty(name) as String?)
        ?: localProps.getProperty(name)
        ?: default

// The site the app opens. Pages that are deployed there show up in the app
// on its next launch; only changes to apk/ need a new APK.
val appUrl = setting("APP_URL", "https://ijishnupr.github.io/exp-tracker/")
val appOrigin = Regex("^(https?://[^/]+)").find(appUrl)!!.groupValues[1]

android {
    namespace = "io.github.ijishnupr.exptracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.ijishnupr.exptracker"
        minSdk = 26
        // 34 rather than 35: 35 forces edge-to-edge drawing, and a WebView
        // does not report the system bar insets to CSS env() reliably.
        targetSdk = 34
        versionCode = setting("VERSION_CODE", "1").toInt()
        versionName = setting("VERSION_NAME", "1.0.0")

        buildConfigField("String", "APP_URL", "\"$appUrl\"")
        buildConfigField("String", "APP_ORIGIN", "\"$appOrigin\"")
        // OAuth "Web client" id of the Firebase project, used for native
        // Google sign-in. See apk/README.md.
        // GitHub repo whose releases carry new APKs (AppUpdater).
        buildConfigField("String", "UPDATE_REPO", "\"${setting("UPDATE_REPO", "ijishnupr/exp-tracker")}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${setting("GOOGLE_WEB_CLIENT_ID")}\"")
    }

    val keystorePath = setting("KEYSTORE_FILE")
    signingConfigs {
        if (keystorePath.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystorePath)
                storePassword = setting("KEYSTORE_PASSWORD")
                keyAlias = setting("KEY_ALIAS", "exptracker")
                keyPassword = setting("KEY_PASSWORD", setting("KEYSTORE_PASSWORD"))
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    lint {
        // Lint runs on every release build; keep a warning from blocking an APK.
        abortOnError = false
        checkReleaseBuilds = false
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
}
