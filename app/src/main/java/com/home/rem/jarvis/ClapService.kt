package com.home.rem.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ArrayBlockingQueue

internal object ClapSession {
    var listening by mutableStateOf(false)
    var detections by mutableStateOf(0)
    var problem by mutableStateOf<String?>(null)
    var voiceStatus by mutableStateOf<String?>(null)
}

class ClapService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val settings by lazy { WakeSettings(this) }
    @Volatile private var running = false
    @Volatile private var sensitivity = 0.4f
    @Volatile private var voiceWorker: VoiceWorker? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastClapWake = -30_000L

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout") // The user can stop the foreground listener at any time. onDestroy releases this lock.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) {
            refreshFeatures()
            return START_NOT_STICKY
        }
        if (intent?.action == RELOAD) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val ongoing = notification()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, ongoing, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else startForeground(1, ongoing)
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:listener").apply { acquire() }
        } catch (_: SecurityException) {
            ClapSession.problem = "Allow microphone access and start listening from the open app."
            stopSelf()
            return START_NOT_STICKY
        }
        Conversation.initialize(this)
        ClapSession.problem = null
        ClapSession.detections = 0
        ClapSession.listening = true
        running = true
        refreshFeatures()
        Thread(::capture, "Jarvis microphone").start()
        return START_NOT_STICKY
    }

    private fun refreshFeatures() {
        sensitivity = settings.clapSensitivity
        if (settings.voiceEnabled) {
            val apps = settings.target?.let { InstalledApps.voiceNames(this, it) }.orEmpty()
            if (voiceWorker?.apps != apps) {
                voiceWorker?.thread?.interrupt()
                ClapSession.voiceStatus = "Loading offline voice…"
                voiceWorker = VoiceWorker(apps).also { it.thread.start() }
            }
        } else if (!settings.voiceEnabled) {
            voiceWorker?.thread?.interrupt()
            voiceWorker = null
            ClapSession.voiceStatus = null
        }
    }

    private fun capture() {
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Microphone permission was revoked")
            }
            val rate = 16_000
            val channels = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            val minimum = AudioRecord.getMinBufferSize(rate, channels, format)
            check(minimum > 0)
            val voiceAudio = if (settings.voiceEnabled) runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, channels, format, maxOf(minimum, 3_200))
            }.getOrNull() else null
            val audio = if (voiceAudio?.state == AudioRecord.STATE_INITIALIZED) voiceAudio else {
                voiceAudio?.release()
                AudioRecord(MediaRecorder.AudioSource.MIC, rate, channels, format, maxOf(minimum, 3_200))
            }
            try {
                if (!running) return
                check(audio.state == AudioRecord.STATE_INITIALIZED)
                audio.startRecording()
                check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val frame = ShortArray(rate / 100)
                val block = ShortArray(frame.size * 4) // Read and feed voice in 40 ms blocks; claps still use 10 ms frames.
                val detector = ClapDetector()
                var offset = 0
                var heardMs = 0L
                while (running) {
                    val read = audio.read(block, offset, block.size - offset)
                    if (!running) break
                    check(read > 0)
                    offset += read
                    if (offset != block.size) continue
                    offset = 0
                    for (index in block.indices step frame.size) {
                        block.copyInto(frame, startIndex = index, endIndex = index + frame.size)
                        heardMs += 10
                        if (detector.accept(frame, heardMs, sensitivity)) {
                            main.post { if (running) handleDoubleClap() }
                        }
                    }
                    voiceWorker?.submit(block, heardMs)
                }
            } finally {
                audio.release()
            }
        } catch (_: RuntimeException) {
            main.post {
                if (running) {
                    ClapSession.problem = "Couldn’t read the microphone. Check permissions or close other apps using it."
                    stopSelf()
                }
            }
        }
    }

    private fun handleDoubleClap() {
        ClapSession.detections++
        if (!settings.clapEnabled || SystemClock.elapsedRealtime() - lastClapWake < 15_000) return
        val target = settings.target ?: return
        lastClapWake = SystemClock.elapsedRealtime()
        TvWake.request(this, target) { result -> Conversation.add("Double clap · $result") }
    }

    private fun handleVoice(phrase: String, appPackage: String?) {
        if (!settings.voiceEnabled) return
        if (phrase.removePrefix("hey ") == "jarvis test voice") {
            Conversation.add("Voice test passed. Jarvis heard “$phrase”.")
            return
        }
        val target = settings.target ?: return Conversation.add("Voice · Set up your TV in Jarvis Settings first.")
        val report: (String) -> Unit = { message -> Conversation.add("Voice · $message") }
        val command = TvRequest.spoken(phrase)
        val launch = command?.remoteAction as? TvRemoteAction.Launch
        when {
            appPackage != null -> InstalledApps.launch(this, target, appPackage, report)
            launch != null && InstalledApps.paired(this, target) -> InstalledApps.launch(this, target, launch.appName, report)
            command == TvRequest.Wake -> TvWake.request(this, target, report)
            command?.remoteAction != null -> {
                if (command == TvRequest.Standby) InstalledApps.cancelLaunch()
                TvRemote.request(this, target, command.remoteAction, report)
            }
        }
    }

    private inner class VoiceWorker(val apps: Map<String, String>) {
        private val blocks = ArrayBlockingQueue<VoiceBlock>(32)
        val thread = Thread(::recognize, "Jarvis offline voice")

        fun submit(samples: ShortArray, at: Long) {
            if (blocks.remainingCapacity() != 0) blocks.offer(VoiceBlock(samples.copyOf(), at))
        }

        private fun recognize() {
            try {
                OfflineVoice.open(this@ClapService, apps.keys).use { recognizer ->
                    blocks.clear()
                    main.post { if (voiceWorker === this) ClapSession.voiceStatus = "Offline voice ready" }
                    var lastAt = -1L
                    while (!Thread.currentThread().isInterrupted) {
                        val block = blocks.take()
                        if (lastAt >= 0 && block.at - lastAt != 40L) recognizer.reset()
                        lastAt = block.at
                        recognizer.accept(block.samples)?.let { command ->
                            main.post { if (running && voiceWorker === this) handleVoice(command, apps[command.removePrefix("hey ")]) }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // The user paused listening or disabled voice.
            } catch (_: Exception) {
                voiceUnavailable()
            } catch (_: LinkageError) {
                voiceUnavailable()
            } catch (_: OutOfMemoryError) {
                voiceUnavailable()
            }
        }

        private fun voiceUnavailable() {
            main.post {
                if (voiceWorker === this) {
                    voiceWorker = null
                    ClapSession.voiceStatus = "Voice unavailable. Clap and chat controls still work."
                }
            }
        }
    }

    private fun notification(): Notification {
        val channel = "jarvis_listener"
        val manager = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "Jarvis listener", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openApp = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(this, 0, openApp, flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, ClapService::class.java).setAction(STOP), flags)
        return builder.setSmallIcon(R.drawable.ic_jarvis_notification).setContentTitle("Jarvis is listening")
            .setContentText("TV commands stay on this phone.").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Pause", stop).build()).build()
    }

    override fun onDestroy() {
        running = false
        voiceWorker?.thread?.interrupt()
        voiceWorker = null
        wakeLock?.let { if (it.isHeld) it.release() }
        ClapSession.listening = false
        ClapSession.voiceStatus = null
        super.onDestroy()
    }

    private data class VoiceBlock(val samples: ShortArray, val at: Long)

    companion object {
        const val RELOAD = "reload"
        private const val STOP = "stop"
    }
}
