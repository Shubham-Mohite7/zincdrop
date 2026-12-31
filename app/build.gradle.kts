plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.zincdrop"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    val envVersionCode = System.getenv("ZINCDROP_VERSION_CODE")?.toIntOrNull()
        ?: (project.findProperty("versionCode") as? String)?.toIntOrNull()
        ?: 1
    val envVersionName = System.getenv("ZINCDROP_VERSION_NAME")?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("versionName") as? String)?.takeIf { it.isNotBlank() }
        ?: "0.1.0"

    defaultConfig {
        applicationId = "com.example.zincdrop"
        minSdk = 29
        targetSdk = 37
        versionCode = envVersionCode
        versionName = envVersionName
        buildConfigField("String", "GITHUB_REPO", "\"Shubham-Mohite7/zincdrop\"")

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    val keystorePath = System.getenv("ZINCDROP_KEYSTORE_PATH")
    val keystorePassword = System.getenv("ZINCDROP_KEYSTORE_PASSWORD")
    val keyAlias = System.getenv("ZINCDROP_KEY_ALIAS")
    val keyPassword = System.getenv("ZINCDROP_KEY_PASSWORD")
    val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
        !keystorePassword.isNullOrBlank() &&
        !keyAlias.isNullOrBlank() &&
        !keyPassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                // Keep release builds installable when CI signing secrets are not yet configured.
                signingConfig = signingConfigs.getByName("debug")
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
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Required by UniFFI-generated Kotlin bindings.
    implementation("${libs.jna.get()}@aar")
}
