// The app: the shared Compose Multiplatform UI (:ui) in one activity, with
// the Android adapters behind it (ShellViewModel, Android*.kt): TextToSpeech,
// AudioRecord and Whisper on ONNX Runtime, the PdfBox writer and reader, the
// encrypted session store in noBackupFilesDir, and Save through SAF. See the
// mirror plan, "Next: the English pilot", block A.
//
// Privacy invariants enforced by the manifest below:
//   - no INTERNET, no ACCESS_NETWORK_STATE — removed from the merged manifest
//     with tools:node="remove" and verified by CI on every artifact;
//   - allowBackup="false" + dataExtractionRules excluding everything;
//   - FLAG_SECURE and setRecentsScreenshotEnabled(false) at runtime.
import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Fails the build when a merged manifest requests a network permission — the
 * first of the three permission layers (tools/audit-permissions.sh has the
 * other two). A library that adds INTERNET is caught here, before any
 * artifact exists, with the variant named.
 */
abstract class VerifyNoNetworkPermissions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val text = mergedManifest.get().asFile.readText()
        val forbidden = Regex("<uses-permission(?:-sdk-23)?[^>]*android:name=\"(android\\.permission\\.(?:INTERNET|ACCESS_NETWORK_STATE))\"")
        val hits = forbidden.findAll(text).map { it.groupValues[1] }.toList()
        if (hits.isNotEmpty()) {
            throw GradleException("${mergedManifest.get().asFile}: the merged manifest requests ${hits.joinToString()}. This app must have no network access.")
        }
        report.get().asFile.writeText("no network permissions\n")
    }
}

val appTestBuildType: String = providers.gradleProperty("ssa.appTestBuildType").orNull ?: "staging"

android {
    namespace = "org.ssa.assistant.app"
    compileSdk = 35

    // The variant :app's instrumentation tests run against (see buildTypes.staging).
    // `-Pssa.appTestBuildType=debug` runs them against debug instead, which the
    // Compose UI test needs: under staging the test APK links against the app
    // APK's R8-shrunk Compose and Kotlin, which it cannot (see staging-rules.pro).
    testBuildType = appTestBuildType

    defaultConfig {
        applicationId = "org.ssa.assistant.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    buildTypes {
        debug {
            // Only the debug build includes x86_64 (for the emulator).
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = true
            // R8 strips Log calls; no crash SDK is linked.
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
        create("staging") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            // am instrument refuses a non-debuggable target. release stays
            // non-debuggable; this flag exists only so the staging test runs.
            isDebuggable = true
            matchingFallbacks += listOf("release")
            proguardFile("staging-rules.pro")
            // The androidTest APK inherits this build type's shrinking too.
            testProguardFiles("staging-rules.pro")
        }
    }

    bundle {
        language {
            enableSplit = false
        }
        // Device targeting for llm_pack (>= 6 GB RAM); see device_targeting_config.xml.
        deviceTargetingConfig = file("device_targeting_config.xml")
    }

    // No asset packs. stt_pack (the whisper.cpp model) was removed on
    // 2026-11-28 (mirror plan D6: speech runs on ONNX Runtime, and no model
    // file goes into the APK). llm_pack is not bundled yet: delivering it to
    // the >= 6 GB group alone needs device-group targeting, which a plain
    // asset pack cannot do — bundletool 1.17 rejects a "#group_" asset folder
    // ("unsupported key 'group'"). It lands with the AI-pack plugin (M6/M7);
    // see llm_pack/build.gradle.kts and TODO.md.

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    // The Compose UI test (src/androidUiTest) runs only against debug; the
    // PDF spike's R8 test (src/androidTest) runs under either.
    if (appTestBuildType == "debug") {
        sourceSets.getByName("androidTest").java.srcDir("src/androidUiTest/kotlin")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":ui"))
    implementation(project(":models"))
    implementation(project(":pdf"))
    // :speech carries the pinned ONNX Runtime AAR that :models' JVM code runs on.
    implementation(project(":speech"))
    implementation(project(":llm"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.core)
    // The screens come from :ui. The androidx Compose BOM (1.7.5) and material3
    // are no longer used here; androidx Compose is pinned below, as in :ui.

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// androidx Compose on Android is pinned to libs.versions.toml's composeAndroid
// (1.11.4). Compose Multiplatform 1.12.2 would bring androidx Compose 1.12.1,
// whose AARs need compileSdk 37 and AGP 9.1; this build has AGP 8.13.2 and
// compileSdk 35, which 1.11.4 accepts. iOS keeps Compose Multiplatform 1.12.2
// unchanged (English pilot, 2026-11-30; mirror plan Progress, block A).
val composeAndroid: String = libs.versions.composeAndroid.get()
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group.startsWith("androidx.compose.")) {
            useVersion(composeAndroid)
            because("androidx Compose 1.12 needs AGP 9.1 and compileSdk 37")
        }
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        // Whisper base.en (English speech), verified against its SHA256SUMS
        // and copied into the APK's assets/whisper-base.en/. WhisperAssets
        // copies it to noBackupFilesDir and checks every file again before
        // ONNX Runtime opens it.
        val whisper = tasks.register<CopyPinnedModel>("copy${name}WhisperModel") {
            sourceDir.set(rootProject.layout.projectDirectory.dir("../models/whisper-base.en"))
            assetPath.set("whisper-base.en")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(whisper, CopyPinnedModel::outputDir)

        // AppModelsTest (src/androidUiTest) reads the pinned speech fixtures.
        if (appTestBuildType == "debug") {
            variant.androidTest?.let { test ->
                val fixtures = tasks.register<CopyPinnedAssets>("copy${name}AppSpeechFixtures") {
                    sourceDir.set(rootProject.layout.projectDirectory.dir("../tests/fixtures/speech"))
                    pins.set(rootProject.layout.projectDirectory.file("models/speech-fixtures.SHA256SUMS"))
                    assetPath.set("fixtures/speech")
                }
                test.sources.resources?.addGeneratedSourceDirectory(fixtures, CopyPinnedAssets::outputDir)
            }
        }
        val verify = tasks.register<VerifyNoNetworkPermissions>("verify${name}NoNetworkPermissions") {
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            report.set(layout.buildDirectory.file("reports/permissions/${variant.name}.txt"))
        }
        // Every way an artifact gets built runs the check first.
        tasks.matching { it.name == "assemble$name" || it.name == "bundle$name" || it.name == "check" }
            .configureEach { dependsOn(verify) }
    }
}

// Kotlin 2.2 and later reject `android { kotlinOptions { ... } }`, so the JVM
// target lives in the Kotlin extension. This is the minimum change the Kotlin
// 2.4.21 upgrade needs (plan, B1).
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
