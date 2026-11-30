import java.io.DataInputStream
import java.lang.Long as JavaLong
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.home.rem.jarvis"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.home.rem.jarvis.compat"
        minSdk = 23
        targetSdk = 35
        versionCode = 11
        versionName = "1.4.0"
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
            if (providers.gradleProperty("jarvisEmulator").isPresent) abiFilters += "x86_64"
        }
    }

    buildFeatures { compose = true }
    androidResources { noCompress += "zip" }
    compileOptions {
        // The speech library uses Java 8 collection APIs that Android 6 does not provide.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("shared/src/main/kotlin"))
}

val voiceAssetDirectory = layout.buildDirectory.dir("generated/voice-assets")
val voiceModel = voiceAssetDirectory.map { it.file("jarvis-en.zip") }
val prepareVoiceModel by tasks.registering {
    val digest = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
    inputs.property("sourceSha256", digest)
    outputs.file(voiceModel)
    doLast {
        fun sha256(file: File): String {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    hash.update(buffer, 0, read)
                }
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
        val output = voiceModel.get().asFile
        if (output.isFile && sha256(output) == digest) return@doLast
        output.parentFile.mkdirs()
        val temporary = output.resolveSibling("jarvis-en.part")
        try {
            val connection = URI("https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip").toURL().openConnection()
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.getInputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
            check(sha256(temporary) == digest) { "Unexpected Jarvis voice model checksum" }
            Files.move(temporary.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
val voiceVocabulary = voiceAssetDirectory.map { it.file("jarvis-voice-words.txt") }
val prepareVoiceVocabulary by tasks.registering {
    dependsOn(prepareVoiceModel)
    inputs.file(voiceModel)
    outputs.file(voiceVocabulary)
    doLast {
        // Read the input symbol table embedded in the bundled OpenFst grammar.
        ZipFile(voiceModel.get().asFile).use { archive ->
            val grammar = archive.getEntry("vosk-model-small-en-us-0.15/graph/Gr.fst")
            DataInputStream(archive.getInputStream(grammar).buffered()).use { input ->
                fun int() = Integer.reverseBytes(input.readInt())
                fun long() = JavaLong.reverseBytes(input.readLong())
                fun symbol(): String {
                    val size = int()
                    check(size in 0..4_096) { "Invalid speech vocabulary entry" }
                    return ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
                }
                check(int() == 0x7eb2fdd6) { "Unexpected speech grammar format" }
                symbol()
                symbol()
                int() // FST version
                check(int() and 1 != 0) { "Speech grammar has no input symbol table" }
                repeat(4) { long() } // Properties, start state, state count and arc count.
                check(int() == 0x7eb2fb74) { "Invalid speech vocabulary table" }
                symbol()
                long() // Next available symbol key.
                val count = long()
                check(count in 1..250_000)
                voiceVocabulary.get().asFile.bufferedWriter(Charsets.UTF_8).use { output ->
                    repeat(count.toInt()) {
                        val word = symbol()
                        long()
                        if (word.isNotBlank() && word.first() !in "<[#") output.appendLine(word)
                    }
                }
            }
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(voiceAssetDirectory)
android.sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/llm-jni"))
tasks.named("preBuild") { dependsOn(prepareVoiceVocabulary) }
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        check(layout.buildDirectory.file("generated/llm-jni/arm64-v8a/libjarvis_llm.so").get().asFile.isFile) {
            "Build the ARM64 engine with tools/build_local_model.py before packaging a release."
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.3")
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    testImplementation("junit:junit:4.13.2")
}
