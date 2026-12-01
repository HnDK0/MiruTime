plugins {
    alias(libs.plugins.android.library)
}

// Vendored from https://github.com/joyeli/yakuyomi-engine (GPL-3.0), commit fa7913a;
// includes upstream PR #1 (head bd1283e: TextRegion layout boxes, line join);
// modified for this repository (build files rewritten, unrelated modules dropped),
// per GPL-3.0 §5(a).
// Only the inference core is kept: NCNN JNI, DBNet detection, grouping, model download.
android {
    namespace = "li.joye.yakuyomi.inference"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        // NCNN ships prebuilt arm64 static libs; other ABIs are not supported by the engine.
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DYAKUYOMI_NIGHT_NATIVE=OFF",
                    "-DYAKUYOMI_NIGHT_PROBE=OFF",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            optIn.add("li.joye.yakuyomi.engine.InternalEngineApi")
        }
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
}
