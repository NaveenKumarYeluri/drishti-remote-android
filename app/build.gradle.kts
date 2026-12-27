import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val appVersionName: String = providers.gradleProperty("versionName").orElse("0.1.0-dev").get()
val appVersionCode: Int = providers.gradleProperty("versionCode").orElse("1").get().toInt()

// Release signing is provided by CI secrets as environment variables. Without them the release
// build stays unsigned, which is fine for local experiments and debug CI artifacts.
val keystoreFile: String? = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }
val keystorePassword: String? = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val keyAliasValue: String? = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val keyPasswordValue: String? = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val hasReleaseSigning = keystoreFile != null && file(keystoreFile).exists() &&
    !keystorePassword.isNullOrEmpty() && !keyAliasValue.isNullOrEmpty() && !keyPasswordValue.isNullOrEmpty()

// Optional persistent debug keystore so CI debug APK artifacts update cleanly across runs.
// Without these env vars a local/Gradle default debug keystore is used.
val debugKeystoreFile: String? = providers.environmentVariable("ANDROID_DEBUG_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }
val debugKeystorePassword: String? = providers.environmentVariable("ANDROID_DEBUG_KEYSTORE_PASSWORD").orNull
val debugKeyAliasValue: String? = providers.environmentVariable("ANDROID_DEBUG_KEY_ALIAS").orNull
val debugKeyPasswordValue: String? = providers.environmentVariable("ANDROID_DEBUG_KEY_PASSWORD").orNull
val hasDebugSigning = debugKeystoreFile != null && file(debugKeystoreFile).exists() &&
    !debugKeystorePassword.isNullOrEmpty() && !debugKeyAliasValue.isNullOrEmpty() && !debugKeyPasswordValue.isNullOrEmpty()

android {
    namespace = "dev.drishti.remote"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "dev.drishti.remote"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        if (hasDebugSigning) {
            getByName("debug") {
                storeFile = file(debugKeystoreFile!!)
                storePassword = debugKeystorePassword
                keyAlias = debugKeyAliasValue
                keyPassword = debugKeyPasswordValue
                storeType = "PKCS12"
            }
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystoreFile!!)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}
