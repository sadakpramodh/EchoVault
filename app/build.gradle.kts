import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

val sherpaOnnxVersion = "2.0.4"
val sherpaOnnxAarFile = layout.buildDirectory.file("transcription/sherpa-onnx-$sherpaOnnxVersion.aar")
val sherpaOnnxAarSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val downloadSherpaOnnxAar = tasks.register("downloadSherpaOnnxAar") {
    val artifact = sherpaOnnxAarFile.get().asFile
    outputs.file(artifact)
    outputs.upToDateWhen { artifact.isFile && sha256Hex(artifact) == sherpaOnnxAarSha256 }
    doLast {
        if (artifact.isFile && sha256Hex(artifact) == sherpaOnnxAarSha256) return@doLast
        artifact.parentFile.mkdirs()
        val partial = File(artifact.parentFile, "${artifact.name}.part")
        val url = URL(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/" +
                "v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar",
        )
        url.openStream().use { input ->
            partial.outputStream().buffered().use { output -> input.copyTo(output) }
        }
        val actualSha256 = sha256Hex(partial)
        if (actualSha256 != sherpaOnnxAarSha256) {
            partial.delete()
            throw GradleException("sherpa-onnx AAR SHA-256 verification failed.")
        }
        Files.move(partial.toPath(), artifact.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.echovault.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.echovault.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.room.runtime)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(libs.tink.android)
    implementation(libs.bouncycastle)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource)
    implementation(libs.media3.common)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(files(sherpaOnnxAarFile))
    ksp(libs.androidx.room.compiler)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

tasks.configureEach {
    if (name.contains("Debug") || name.contains("Release")) {
        dependsOn(downloadSherpaOnnxAar)
    }
}
