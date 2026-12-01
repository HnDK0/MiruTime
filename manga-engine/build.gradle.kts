plugins {
    alias(libs.plugins.android.library)
}

// Vendored from https://github.com/joyeli/yakuyomi-engine (GPL-3.0), commit fa7913a;
// includes upstream PR #1 (head bd1283e: colour/plane background erase);
// modified for this repository (build files rewritten, unrelated modules dropped),
// per GPL-3.0 §5(a).
// Detection/OCR/erase/typeset stages. The LLM translator, night reading and the sandbox are not vendored.
android {
    namespace = "li.joye.yakuyomi.engine"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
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
    api(project(":manga-vision"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
}
