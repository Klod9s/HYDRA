plugins {
    id("com.android.application")
}
// Use the same release signing configuration as ONYX for signature-only companion APIs.
// Secrets are supplied locally or by CI, never checked into the repository.
val releaseStoreFile = providers.environmentVariable("ONYX_KEYSTORE_PATH").orNull
val releaseStorePassword = providers.environmentVariable("ONYX_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ONYX_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ONYX_KEY_PASSWORD").orNull
val releaseSigningValues = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
val hasReleaseSigning = releaseSigningValues.all { !it.isNullOrBlank() }
require(releaseSigningValues.none { !it.isNullOrBlank() } || hasReleaseSigning) {
    "Supply all four ONYX release signing environment variables or none."
}
android {
    namespace = "com.hydra.kernelmanager"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "com.hydra.kernelmanager"
        minSdk = 26
        targetSdk = 37
        versionCode = 46
        versionName = "0.7.0-dev"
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
