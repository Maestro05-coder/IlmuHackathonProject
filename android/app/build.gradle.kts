plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.ilmu.photocleaner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ilmu.photocleaner"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    }

    sourceSets {
        getByName("main") {
            // Rust core built by scripts/build-rust-android.sh.
            jniLibs.srcDir("src/main/jniLibs")
        }
    }

    lint {
        // WHY: the committed UniFFI-generated bindings use java.lang.ref.Cleaner
        // (API 33) with a runtime guard we don't own. Baseline the pre-existing
        // error instead of disabling the check — new NewApi issues still fail.
        baseline = file("lint-baseline.xml")
    }
}

// Build the Rust core and copy the .so files into jniLibs before Kotlin
// compilation. Runs only when cargo + the NDK are available, so machines
// without the toolchain can still build with a previously copied binary.
val buildRust by tasks.registering(Exec::class) {
    workingDir(rootDir.parentFile.resolve("scripts"))
    commandLine("bash", "build-rust-android.sh")
    onlyIf {
        val hasCargo = ProcessBuilder("bash", "-c", "command -v cargo >/dev/null 2>&1")
            .start().waitFor() == 0
        val sdk = File(System.getenv("ANDROID_HOME") ?: "${System.getProperty("user.home")}/Android/Sdk")
        val hasNdk = sdk.resolve("ndk").listFiles()?.isNotEmpty() == true
        hasCargo && hasNdk
    }
}

tasks.named("preBuild") { dependsOn(buildRust) }

dependencies {
    // UniFFI runtime for the Rust core bridge (libphotocleaner.so).
    implementation("net.java.dev.jna:jna:5.14.0@aar")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)

    // Image loading from MediaStore content URIs.
    implementation(libs.coil.compose)
    implementation(libs.exifinterface)

    // ML Kit on-device image labeling — the CategoryClassifier's engine.
    implementation(libs.mlkit.image.labeling)

    // Room classification cache (entity persistence for ML results).
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    debugImplementation(libs.compose.ui.tooling)
}
