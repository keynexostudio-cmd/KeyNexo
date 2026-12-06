import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val releaseStoreFilePath: String? =
    keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYNEXO_STORE_FILE")?.takeIf { it.isNotBlank() }
val releaseStorePassword: String? =
    keystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYNEXO_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeyAlias: String? =
    keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYNEXO_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword: String? =
    keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
        ?: System.getenv("KEYNEXO_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasAuthorizedReleaseSigning =
    releaseStoreFilePath != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null &&
        file(releaseStoreFilePath).exists()

android {
    namespace = "com.androidremote"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.androidremote"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.0.1"
    }

    signingConfigs {
        if (hasAuthorizedReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasAuthorizedReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get()
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.bouncycastle.bcprov)
    testImplementation(libs.junit)
}
