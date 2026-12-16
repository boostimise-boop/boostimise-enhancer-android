import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// The Python that Chaquopy uses to run pip while building (it must be the same minor version as the
// Python on the phone, 3.10). Default: the Windows launcher's 3.10; override with python.build=... in
// local.properties.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val buildPythonCmd: List<String> = (localProps.getProperty("python.build") ?: "py -3.10").split(" ")
    .filter { it.isNotBlank() }

android {
    namespace = "com.boostimise.enhancer"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.boostimise.enhancer"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
        // The Python packages (OpenCV) and ONNX Runtime are packed for 64-bit ARM phones (nearly every
        // phone made since 2017).
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Installing the APK by hand ("sideloading") only needs it to be signed; the debug key does that.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The release APK is built for sideloading; a lint report is not needed to build it (WorkService.onTimeout is
    // API 35 and minSdk is 29, which lint would otherwise stop on).
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES")
    }
}

chaquopy {
    defaultConfig {
        version = "3.10"
        buildPython(*buildPythonCmd.toTypedArray())
        pip {
            install("numpy==1.26.2")
            install("opencv-python==4.5.1.48")
            install("Pillow==11.0.0")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.0")
    implementation("io.michaelrocks:libphonenumber-android:8.13.55")   // 9.x needs compileSdk 36

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
}
