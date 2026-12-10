import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

val bundledOcr = rootProject.layout.projectDirectory.dir("validation/raw/providers/ocr-app-standard-r28c")

android {
    namespace = "app.pristinepage.image"
    compileSdk = libs.versions.compileSdk.get().toInt()
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testApplicationId = "app.pristinepage.debug.test"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk.abiFilters += "arm64-v8a"
    }
    sourceSets.getByName("main").java.srcDir(bundledOcr.dir("catalog"))
    val localDevelopmentSigning = signingConfigs.create("localDevelopment") {
        // Reuse the exact S-01/I-01 key/test package, like data's self-target test APK. Never generate a global key; only one module's test APK is installed at a time on the owned P-04 instance. The password is the public Android debug convention, not a production secret.
        storeFile = rootProject.file(".local-signing/debug.keystore")
        storeType = "PKCS12"
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }
    buildTypes {
        debug { signingConfig = localDevelopmentSigning }
        release { signingConfig = null }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = false
}
tasks.named("preBuild") { dependsOn(rootProject.tasks.named("verifyBundledOcr")) }
kotlin {
    jvmToolchain(21)
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}
dependencies {
    // AGP cannot package a local AAR from this library. The app packages the exact AAR behind these classes.
    compileOnly(files(bundledOcr.file("classes.jar")))
    // T-08 approved runtime for the exact DocQuad and Paddle UVDoc assets. It is present in
    // every app variant; whether a provider can run is decided at runtime by the verified
    // private asset, device ABI/API and the image ledger. Release redistribution still
    // depends on the recorded native notice and asset-rights review.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.exifinterface)
    testImplementation(project(":test-fixtures"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // The production data dependency owns Room; expose its already-approved runtime API only to real cross-module instrumentation fixtures.
    androidTestImplementation(libs.room.runtime)
}
