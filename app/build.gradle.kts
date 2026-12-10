import com.android.build.api.artifact.SingleArtifact
import java.security.MessageDigest
import java.util.Properties
import org.gradle.api.GradleException
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val minimumApi = libs.versions.minSdk.get().toInt()
val bundledOcr = rootProject.layout.projectDirectory.dir("validation/raw/providers/ocr-app-standard-r28c")
val coldFilesWitness = providers.gradleProperty("pristinepageColdFilesWitness").map { it == "true" }.orElse(false)

// Model bytes are never tracked. The publication path accepts only an explicit private
// directory, verifies each exact file before packaging, and fails closed on absence or
// any length/digest mismatch. Default and debug builds neither read nor package it.
val publicationBuild = providers.gradleProperty("pristinepagePublication").map { it.toBoolean() }.orElse(false)
val publicationModelsDir = providers.gradleProperty("pristinepagePublicationModelsDir")
val publicationModelFiles = listOf(
    Triple("docquadnet256_trained_opset17.ort", 13_404_960L, "f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a"),
    Triple("uvdoc-inference.onnx", 31_684_150L, "54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6"),
    Triple("gcdrnet_gcnet_sim.onnx", 5_958_076L, "403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3"),
    Triple("gcdrnet_drnet_sim.onnx", 16_015_066L, "98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94"),
)
val publicationModelsAssets = layout.buildDirectory.dir("generated/publicationModels/assets")
// The notice bundle is static source, but its exact inventory is a release identity: a
// missing, changed or unpinned notice must stop the publication build just like a model.
// The verifier is shared with CI and the post-build AAB/APK check; it never silently
// accepts a partial bundle.
val verifyPublicationNotices = tasks.register<Exec>("verifyPublicationNotices") {
    group = "build"
    description = "Fail closed when a required publication notice is missing or changed."
    workingDir(rootDir)
    commandLine("python", "-B", "validation/release/verify_publication_assets.py", "source",
        layout.projectDirectory.dir("src/main/assets").asFile.absolutePath)
    inputs.dir(layout.projectDirectory.dir("src/main/assets/notices"))
    inputs.file(rootProject.layout.projectDirectory.file("validation/release/publication/required-publication-assets.json"))
    // Always re-verify: a stale task result must not hide a changed or removed notice.
    outputs.upToDateWhen { false }
}
val preparePublicationModels = tasks.register("preparePublicationModels") {
    group = "build"
    description = "Verify and stage the exact rights-approved models for a publication release build."
    outputs.dir(publicationModelsAssets)
    // Always re-verify: a stale generated directory must not let a missing or changed
    // source file pass because Gradle considered the previous output up to date.
    outputs.upToDateWhen { false }
    doLast {
        val source = publicationModelsDir.orNull?.let { file(it) }
            ?: throw GradleException("Publication build requires -PpristinepagePublicationModelsDir=<verified model directory>.")
        if (!source.isDirectory) {
            throw GradleException("Publication model directory does not exist: ${source.absolutePath}")
        }
        val target = publicationModelsAssets.get().asFile.resolve("models")
        if (target.exists()) target.deleteRecursively()
        target.mkdirs()
        for ((name, expectedBytes, expectedSha256) in publicationModelFiles) {
            val input = source.resolve(name)
            if (!input.isFile) {
                throw GradleException("Publication model missing: ${input.absolutePath}. Expected $expectedBytes bytes with SHA-256 $expectedSha256; no build was produced.")
            }
            if (input.length() != expectedBytes) {
                throw GradleException("Publication model size mismatch for ${input.name}: expected $expectedBytes, found ${input.length()}. Refusing to package unverified bytes.")
            }
            val actualSha256 = MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (actualSha256 != expectedSha256) {
                throw GradleException("Publication model hash mismatch for ${input.name}: expected $expectedSha256, found $actualSha256. Refusing to package unverified bytes.")
            }
            input.copyTo(target.resolve(name), overwrite = true)
        }
    }
}
if (publicationBuild.get()) {
    // Release only. The explicit property is part of the release build identity; a default
    // build never binds this generated directory or executes the verification task.
    androidComponents {
        onVariants { variant ->
            if (variant.buildType == "release") {
                variant.sources.assets?.addStaticSourceDirectory(publicationModelsAssets.get().asFile.absolutePath)
            }
        }
    }
    tasks.matching {
        it.name == "mergeReleaseAssets" ||
            it.name.startsWith("generateReleaseLint") ||
            it.name == "lintVitalAnalyzeRelease"
    }.configureEach { dependsOn(preparePublicationModels, verifyPublicationNotices) }
}

val signingProperties: Properties? = providers.gradleProperty("pristinepageSigningProperties").orNull?.let { path ->
    val file = rootProject.file(path)
    if (!file.isFile) throw GradleException("Signing properties file does not exist: ${file.absolutePath}")
    Properties().apply { file.inputStream().use { load(it) } }
}
if (publicationBuild.get() && signingProperties == null) {
    throw GradleException("Publication build requires -PpristinepageSigningProperties=<untracked signing properties file>.")
}
if (!publicationBuild.get() && signingProperties != null) {
    throw GradleException("Release signing properties require -PpristinepagePublication=true; a model-free unsigned release is the only default release shape.")
}

android {
    namespace = "app.pristinepage"
    compileSdk = libs.versions.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        applicationId = "app.pristinepage"
        minSdk = minimumApi
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = libs.versions.appVersionCode.get().toInt()
        versionName = libs.versions.appVersionName.get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("int", "MIN_API", minimumApi.toString())
        ndk.abiFilters += "arm64-v8a"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets.getByName("main").assets.srcDir(bundledOcr.dir("assets"))
    // Pure validation-only scope checks execute identically in host regressions and instrumentation, never in either production or debug application artifacts.
    sourceSets.getByName("test").java.srcDir("src/sharedTest/kotlin")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/kotlin")
    if (coldFilesWitness.get()) {
        // Real Files still uses Android's external-storage provider. Do not package an unrelated fixture root that DocumentsUI can start independently.
        sourceSets.getByName("androidTest").manifest.srcFile("src/androidTestColdFiles/AndroidManifest.xml")
    }
    val localDevelopmentSigning = signingConfigs.create("localDevelopment") {
        // S-01 approves this disposable local identity only. The password is the public Android debug convention, not a production secret. Never fall back to Android's global debug key or apply this configuration to release.
        storeFile = rootProject.file(".local-signing/debug.keystore")
        storeType = "PKCS12"
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }
    val publicationSigning = signingProperties?.let { props ->
        fun required(name: String): String = props.getProperty(name)?.takeIf { it.isNotBlank() }
            ?: throw GradleException("Signing properties are missing '$name'.")
        signingConfigs.create("publicationUpload") {
            storeFile = rootProject.file(required("storeFile"))
            storeType = props.getProperty("storeType", "PKCS12")
            storePassword = required("storePassword")
            keyAlias = required("keyAlias")
            keyPassword = required("keyPassword")
            // The upload key is registered under Play App Signing; no other signer may apply.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            signingConfig = localDevelopmentSigning
        }
        release {
            isMinifyEnabled = false
            signingConfig = publicationSigning
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = false
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}
tasks.named("preBuild") { dependsOn(rootProject.tasks.named("verifyBundledOcr")) }
kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

// Artifact providers carry producer dependencies: the assertions always see this build's merged debug/release manifests, never stale hard-coded AGP intermediate paths. Source backup XML and its merged references are checked together; packaged resource inspection remains a separate APK gate.
androidComponents {
    onVariants { variant ->
        val mergedManifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
        tasks.withType<Test>().configureEach {
            inputs.file(mergedManifest).withPropertyName("${variant.name}PolicyManifest")
            doFirst {
                systemProperty("pristinepage.manifest.${variant.name}", mergedManifest.get().asFile.absolutePath)
            }
        }
    }
}
tasks.withType<Test>().configureEach {
    val policyResources = layout.projectDirectory.dir("src/main/res/xml")
    inputs.dir(policyResources).withPropertyName("backupPolicyResources")
    systemProperty("pristinepage.policyResourceDir", policyResources.asFile.absolutePath)
}

dependencies {
    constraints {
        // Activity 1.13.0 requests 1.0.0; retain the already verified 1.0.2 used by the previous app.
        implementation(libs.androidx.navigationevent)
        implementation(libs.androidx.navigationevent.compose)
    }
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":image-android"))
    implementation(files(bundledOcr.file("tesseract4android.aar")))
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    // SimpleStorage needs this version in the app; standalone module graphs keep the original pin.
    implementation(libs.kotlinx.coroutines.android.app)
    implementation(libs.work.runtime.ktx)
    implementation(libs.simple.storage)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(project(":test-fixtures"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.ui.test.junit4)
}
