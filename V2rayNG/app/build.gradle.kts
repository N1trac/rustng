plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.jaredsburrows.license")
}

val enableRustCore = providers.gradleProperty("enableRustCore").map(String::toBoolean).orElse(true)
val enableRustTun = providers.gradleProperty("enableRustTun").map(String::toBoolean).orElse(false)
val rustWorkspace = rootProject.layout.projectDirectory.dir("../rust-core")
val rustJniDir = layout.buildDirectory.dir("generated/rust/jniLibs")
val rustKotlinDir = layout.buildDirectory.dir("generated/rust/kotlin")

android {
    namespace = "com.v2ray.ang"
    compileSdk = 37

    defaultConfig {
        buildConfigField("boolean", "RUST_TUN", (enableRustCore.get() && enableRustTun.get()).toString())
        applicationId = "com.v2ray.ang.rustng"
        minSdk = 24
        targetSdk = 37
        versionCode = 760
        versionName = "1.1.1"

        val abiFilterList = (properties["ABI_FILTERS"] as? String)?.split(';')
        splits {
            abi {
                isEnable = true
                reset()
                if (!abiFilterList.isNullOrEmpty()) {
                    include(*abiFilterList.toTypedArray())
                } else if (enableRustCore.get()) {
                    include("arm64-v8a", "x86_64")
                } else {
                    include(
                        "arm64-v8a",
                        "armeabi-v7a",
                        "x86_64",
                        "x86"
                    )
                }
                isUniversalApk = abiFilterList.isNullOrEmpty()
            }
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("fdroid") {
            dimension = "distribution"
            applicationIdSuffix = ".fdroid"
            buildConfigField("String", "DISTRIBUTION", "\"F-Droid\"")
        }
        create("playstore") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"Play Store\"")
        }
    }

    sourceSets {
        if (enableRustCore.get()) {
            getByName("test").java.srcDir("src/rustTest/java")
        }
        getByName("main") {
            jniLibs.srcDirs("libs")
            if (enableRustCore.get()) {
                jniLibs.srcDir(rustJniDir.get().asFile)
                java.srcDir(rustKotlinDir.get().asFile)
                java.srcDir("src/rust/java")
            } else {
                java.srcDir("src/legacy/java")
            }
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    applicationVariants.all {
        val variant = this
        variant.resValue("string", "shortcut_target_package", variant.applicationId)
        val isFdroid = variant.productFlavors.any { it.name == "fdroid" }
        if (isFdroid) {
            val versionCodes =
                mapOf(
                    "armeabi-v7a" to 2, "arm64-v8a" to 1, "x86" to 4, "x86_64" to 3, "universal" to 0
                )

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = output.getFilter("ABI") ?: "universal"
                    output.outputFileName = "RustNG_${variant.versionName}-fdroid_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (100 * variant.versionCode + versionCodes[abi]!!).plus(5000000)
                    } else {
                        return@forEach
                    }
                }
        } else {
            val versionCodes =
                mapOf("armeabi-v7a" to 4, "arm64-v8a" to 4, "x86" to 4, "x86_64" to 4, "universal" to 4)

            variant.outputs
                .map { it as com.android.build.gradle.internal.api.ApkVariantOutputImpl }
                .forEach { output ->
                    val abi = if (output.getFilter("ABI") != null)
                        output.getFilter("ABI")
                    else
                        "universal"

                    output.outputFileName = "RustNG_${variant.versionName}_${abi}.apk"
                    if (versionCodes.containsKey(abi)) {
                        output.versionCodeOverride =
                            (1000000 * versionCodes[abi]!!).plus(variant.versionCode)
                    } else {
                        return@forEach
                    }
                }
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
        compose = true
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf(
            "en",
            "zh-rCN",
            "zh-rTW",
            "vi",
            "ru",
            "fa",
            "ar",
            "az",
            "bn",
            "bqi-rIR"
        )
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            // Treat Jupiter discovery warnings as failures: JUnit 4 failed on an invalid @Test
            // method, such as one that returns a value, while Jupiter only warns and skips it.
            // The key is @API(status = EXPERIMENTAL) in JUnit 6; after a JUnit upgrade, check
            // that a temporary `@Test fun probe() = 1` still fails the unit test task.
            it.systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
        }
    }

}

if (enableRustCore.get()) {
    val rustInputs = fileTree(rustWorkspace) {
        include("Cargo.toml", "Cargo.lock", "*/Cargo.toml", "*/uniffi.toml", "*/src/**/*.rs")
    }
    val buildRustCore = tasks.register<Exec>("buildRustCore") {
        workingDir(rustWorkspace.asFile)
        inputs.files(rustInputs).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(rustJniDir)
        commandLine(
            "cargo", "ndk", "-t", "arm64-v8a", "-t", "x86_64", "--platform", "24",
            "-o", rustJniDir.get().asFile.absolutePath,
            "build", "--release", "--locked", "-p", "ffi-bridge",
        )
    }
    val generateRustBindings = tasks.register<Exec>("generateRustBindings") {
        dependsOn(buildRustCore)
        workingDir(rustWorkspace.asFile)
        inputs.files(rustInputs).withPathSensitivity(PathSensitivity.RELATIVE)
        val library = rustJniDir.map { it.file("arm64-v8a/libffi_bridge.so") }
        inputs.file(library)
        outputs.dir(rustKotlinDir)
        commandLine(
            "cargo", "run", "--release", "--locked", "-p", "ffi-bridge",
            "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
            "generate", "--library", library.get().asFile.absolutePath, "--language", "kotlin",
            "--out-dir", rustKotlinDir.get().asFile.absolutePath,
        )
    }
    tasks.named("preBuild") { dependsOn(generateRustBindings) }
    val hostLibrary = rustWorkspace.file("target/debug/" + System.mapLibraryName("ffi_bridge"))
    val buildRustTestLibrary = tasks.register<Exec>("buildRustTestLibrary") {
        workingDir(rustWorkspace.asFile)
        inputs.files(rustInputs).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.file(hostLibrary)
        commandLine("cargo", "build", "--locked", "-p", "ffi-bridge", "--lib")
    }
    tasks.withType<Test>().configureEach {
        dependsOn(buildRustTestLibrary)
        inputs.file(hostLibrary)
        systemProperty("jna.library.path", hostLibrary.asFile.parent)
    }
    dependencies.add("implementation", "net.java.dev.jna:jna:5.18.1@aar")
    dependencies.add("testRuntimeOnly", "net.java.dev.jna:jna:5.18.1@jar")
}

dependencies {
    // Core Libraries
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // AndroidX Core Libraries
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Compose Libraries
    implementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coil.compose)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Data and Storage Libraries
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)

    // Reactive and Utility Libraries
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)

    // QR Code: CameraX + ZXing
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.compose)
    implementation(libs.core) // zxing core

    // AndroidX Lifecycle and Architecture Components
    implementation(libs.lifecycle.viewmodel.ktx)
    implementation(libs.lifecycle.runtime.ktx)

    // Background Task Libraries
    implementation(libs.work.runtime.ktx)
    implementation(libs.work.multiprocess)

    // Reorderable list
    implementation(libs.reorderable)

    // Testing Libraries
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
