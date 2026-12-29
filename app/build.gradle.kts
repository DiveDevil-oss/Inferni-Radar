import java.util.Properties

plugins { id("com.android.application") }

val keys = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.inferni.radar"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.inferni.radar"
        minSdk = 31
        targetSdk = 36
        versionCode = 5
        versionName = "0.5.0"
        buildConfigField("String", "RELEASES", "\"https://api.github.com/repos/DiveDevil-oss/Inferni-Radar/releases/latest\"")
        // A pre-release with a fixed tag, so the app never takes it for a new version of itself.
        buildConfigField("String", "LIMITS", "\"https://github.com/DiveDevil-oss/Inferni-Radar/releases/download/speed-limits/limits-gb.bin\"")
    }
    if (keys.isNotEmpty()) signingConfigs.create("own") {
        storeFile = file(keys.getProperty("file"))
        storePassword = keys.getProperty("password")
        keyAlias = keys.getProperty("alias")
        keyPassword = keys.getProperty("password")
    }
    buildFeatures { buildConfig = true }
    // Only for trying out app updates against a pretend release on this PC.
    buildTypes.getByName("debug") {
        signingConfigs.findByName("own")?.let { signingConfig = it }
        (project.findProperty("releasesUrl") as String?)?.let { buildConfigField("String", "RELEASES", "\"$it\"") }
        (project.findProperty("limitsUrl") as String?)?.let { buildConfigField("String", "LIMITS", "\"$it\"") }
    }
    buildTypes.getByName("release") { signingConfig = signingConfigs.findByName("own") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies { testImplementation("junit:junit:4.13.2") }

tasks.withType<Test>().configureEach { maxHeapSize = "2g" }
