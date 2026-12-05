plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.mirutime.manga"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            optIn.add("li.joye.yakuyomi.engine.InternalEngineApi")
        }
    }
}

dependencies {
    api(project(":manga-engine"))
    implementation(project(":core-log"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    // Second OCR backend: PP-OCR multilingual recognition runs on ONNX Runtime.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")

    testImplementation(libs.junit)
}
