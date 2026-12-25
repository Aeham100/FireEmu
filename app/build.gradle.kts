plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.fireemu"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fireemu"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.0.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The native core is built for every ABI Android Studio ships to a
        // device/emulator. The QEMU-linked build follows the same ABIs.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += listOf("-DANDROID_STL=c++_static")
                // Optional QEMU-linked core (see native/README.md):
                //   ./gradlew assembleDebug -PfireemuWithQemu=true -PqemuBuildDir=/path/to/qemu-build
                val withQemu = project.findProperty("fireemuWithQemu")?.toString() == "true"
                val qemuDir = project.findProperty("qemuBuildDir")?.toString()
                if (withQemu) {
                    arguments += listOf("-DFIREEMU_WITH_QEMU=ON")
                    if (!qemuDir.isNullOrBlank()) {
                        arguments += listOf("-DQEMU_BUILD_DIR=$qemuDir")
                    }
                }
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
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "27.1.12297006"

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.tooling.preview)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
