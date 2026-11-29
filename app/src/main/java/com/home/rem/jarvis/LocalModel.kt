package com.home.rem.jarvis

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

internal object NativeModel {
    val available: Boolean by lazy {
        Process.is64Bit() && runCatching { System.loadLibrary("jarvis_llm") }.isSuccess
    }

    external fun infer(path: ByteArray, prompt: ByteArray, id: Int, threads: Int): ByteArray
    external fun cancel(id: Int)
}

internal class LocalModel private constructor(private val context: Context) {
    private val folder = File(context.noBackupFilesDir, "offline_model")
    private val model = File(folder, "qwen2.5-0.5b.gguf")
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "Jarvis local model")
    }
    private val main = Handler(Looper.getMainLooper())
    private var requestId = 0
    @Volatile private var cancelInstall = false
    private var lastCancelled = -1
    val supported: Boolean get() = NativeModel.available
    var installed by mutableStateOf(model.isFile)
        private set
    var installing by mutableStateOf(false)
        private set
    var replying by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0f)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    val isReady: Boolean get() = installed && supported

    fun installFromDownload() = install { openModelStream() }
    fun installFromFile(uri: Uri) = install {
        context.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException("Couldn’t open that file.")
    }

    private fun install(input: () -> InputStream) {
        if (!supported || installing || replying) return
        installing = true
        cancelInstall = false
        notice = null
        progress = 0f
        worker.execute {
            val part = File(folder, "model.part")
            val outcome = runCatching {
                folder.mkdirs()
                check(folder.usableSpace > MODEL_BYTES + 30_000_000L) { "Free at least 550 MB before installing the model." }
                val sha = MessageDigest.getInstance("SHA-256")
                input().buffered().use { source ->
                    part.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        var lastPercent = -1
                        while (!cancelInstall) {
                            val read = source.read(buffer)
                            if (read < 0) break
                            bytes += read
                            check(bytes <= MODEL_BYTES) { "Choose the recommended Qwen2.5 0.5B model file." }
                            sha.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            val percent = (100 * bytes / MODEL_BYTES).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                main.post { progress = percent / 100f }
                            }
                        }
                        check(!cancelInstall) { "Model installation cancelled." }
                        val checksum = sha.digest().joinToString("") { "%02x".format(it) }
                        check(bytes == MODEL_BYTES && checksum == MODEL_DIGEST) { "That file didn’t match the recommended model." }
                    }
                }
                check(!cancelInstall) { "Model installation cancelled." }
                check(part.renameTo(model)) { "Couldn’t save the model. Check available space." }
            }
            part.delete()
            main.post {
                installing = false
                installed = model.isFile
                notice = if (outcome.isSuccess) "Model installed. Replies now run on this phone."
                    else if (cancelInstall) "Model installation cancelled."
                    else outcome.exceptionOrNull()?.let {
                        if (it is IllegalArgumentException || it is IllegalStateException) it.message
                        else "Couldn’t install the model. Check the download or import the file again."
                    }
            }
        }
    }

    private fun openModelStream(): InputStream {
        val connection = URL(MODEL_URL).openConnection() as HttpsURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        return try {
            val stream = connection.inputStream
            object : java.io.FilterInputStream(stream) {
                override fun close() { try { super.close() } finally { connection.disconnect() } }
            }
        } catch (failure: Exception) {
            connection.disconnect()
            throw failure
        }
    }

    fun cancelInstallation() { cancelInstall = true }

    fun remove() {
        if (installing || replying) return
        if (model.delete() || !model.exists()) {
            installed = false
            notice = "Local model removed."
        } else notice = "Couldn’t remove the model."
    }

    fun reply(prompt: String, result: (String) -> Unit) {
        if (!isReady) { result("Install the optional model in Offline AI settings first."); return }
        if (replying) { result("Jarvis is already working on a reply. You can stop it and try again."); return }
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        if (info.lowMemory || info.availMem < 512L * 1024 * 1024) {
            result("There isn’t enough free memory for a local reply. Close other apps or pause offline voice and try again.")
            return
        }
        val id = ++requestId
        val threads = if (ClapSession.listening) 1 else 2
        val previous = Conversation.messages.dropLast(1).takeLast(4).joinToString("\n") { message ->
            "${if (message.fromUser) "User" else "Jarvis"}: ${message.text.take(100)}"
        }
        val contextual = if (previous.isBlank()) prompt.take(670)
            else "Recent conversation:\n$previous\nCurrent question: ${prompt.take(490)}"
        replying = true
        worker.execute {
            val answer = runCatching {
                val plain = contextual.replace("<|im_start|>", "").replace("<|im_end|>", "")
                NativeModel.infer(model.absolutePath.encodeToByteArray(), plain.encodeToByteArray(), id, threads)
                    .decodeToString().trim().ifEmpty { "The model didn’t produce a reply. Try a shorter question." }
            }.getOrElse { error ->
                if (error is IllegalStateException) error.message.orEmpty()
                else "The local model couldn’t answer on this phone. TV commands are still available."
            }
            main.post {
                replying = false
                result(if (lastCancelled == id) "Local reply stopped." else answer)
            }
        }
    }

    fun stopReply() {
        if (!replying) return
        lastCancelled = requestId
        NativeModel.cancel(requestId)
    }

    companion object {
        const val MODEL_URL = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
        const val MODEL_BYTES = 491_400_032L
        private const val MODEL_DIGEST = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"
        private var instance: LocalModel? = null
        fun get(context: Context): LocalModel = instance ?: LocalModel(context.applicationContext).also { instance = it }
    }
}
