import java.util.Locale

plugins {
    id("com.android.application")
}
// HYDRA has its own release signing key; companion trust is configured separately.
// Secrets are supplied locally or by CI, never checked into the repository.
val releaseStoreFile = providers.environmentVariable("HYDRA_KEYSTORE_PATH").orNull
val releaseStorePassword = providers.environmentVariable("HYDRA_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("HYDRA_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("HYDRA_KEY_PASSWORD").orNull
val releaseSigningValues = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val hasReleaseSigning = releaseSigningValues.all { !it.isNullOrBlank() }
require(releaseSigningValues.none { !it.isNullOrBlank() } || hasReleaseSigning) {
    "Supply all four HYDRA release signing environment variables or none."
}
// Public SHA-256 certificate digest of the companion APK, not a signing secret.
// Default is ONYX's verified release signer; override only for local testing.
val companionPin = providers.gradleProperty("ONYX_CERT_SHA256")
    .orElse(providers.environmentVariable("ONYX_CERT_SHA256"))
    .orElse("2F097A5FF900F39D9F3A2F0476C83E9802DF6836497D690F251841AAA305836B").get().trim().replace(":", "").uppercase(Locale.ROOT)
require(companionPin.isEmpty() || companionPin.matches(Regex("[0-9A-F]{64}"))) {
    "ONYX_CERT_SHA256 must be a SHA-256 signing certificate digest (64 hex digits)."
}

// Keep ordinary debug tests available; opt into the actual signed release for companion integration.
val releaseInstrumentation = providers.gradleProperty("hydraReleaseInstrumentation").orNull == "true"
require(!releaseInstrumentation || hasReleaseSigning) {
    "Release instrumentation requires all four HYDRA release signing environment variables."
}

android {
    testBuildType = if (releaseInstrumentation) "release" else "debug"
    namespace = "com.hydra.kernelmanager"
    compileSdk { version = release(37) }
    defaultConfig {
        resValue("string", "companion_cert_sha256", companionPin.ifEmpty { "UNCONFIGURED" })
        manifestPlaceholders["foregroundProtection"] = if (companionPin.isEmpty()) "signature" else "signature|knownSigner"
        applicationId = "com.hydra.kernelmanager"
        minSdk = 26
        targetSdk = 37
        versionCode = 48
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        release {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures {
        resValues = true
        aidl = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
dependencies {
    compileOnly(project(":task-listener-stubs"))
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core:1.15.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.6.2")
    implementation("androidx.lifecycle:lifecycle-livedata-core:2.6.2")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
