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
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ArrayBlockingQueue
import kotlin.math.sqrt

internal object ClapSession {
    var listening by mutableStateOf(false)
    var detections by mutableStateOf(0)
    var problem by mutableStateOf<String?>(null)
    var voiceStatus by mutableStateOf<String?>(null)
    var voiceLevel by mutableStateOf<Int?>(null)
}

class ClapService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val settings by lazy { WakeSettings(this) }
    @Volatile private var running = false
    @Volatile private var sensitivity = 0.4f
    @Volatile private var voiceWorker: VoiceWorker? = null
    private var captureThread: Thread? = null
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
            return START_STICKY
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
        captureThread = Thread(::capture, "Jarvis microphone").also { it.start() }
        return START_STICKY
    }

    private fun refreshFeatures() {
        sensitivity = settings.clapSensitivity
        if (settings.voiceEnabled) {
            val apps = settings.target?.let { InstalledApps.voiceNames(this, it) }.orEmpty()
            val trigger = settings.voiceTrigger
            if (voiceWorker?.apps != apps || voiceWorker?.trigger != trigger) {
                voiceWorker?.thread?.interrupt()
                ClapSession.voiceStatus = "Loading offline voice…"
                ClapSession.voiceLevel = null
                val worker = VoiceWorker(apps, trigger)
                voiceWorker = worker
                worker.thread.start()
            }
        } else if (!settings.voiceEnabled) {
            voiceWorker?.thread?.interrupt()
            voiceWorker = null
            ClapSession.voiceStatus = null
            ClapSession.voiceLevel = null
        }
    }

    private fun capture() {
        var delayMs = 1_000L
        while (running) {
            try {
                captureAudio()
                return
            } catch (_: SecurityException) {
                main.post {
                    if (running) {
                        ClapSession.problem = "Allow microphone access in Android settings."
                        stopSelf()
                    }
                }
                return
            } catch (_: RuntimeException) {
                main.post { if (running) ClapSession.problem = "Microphone interrupted. Jarvis is reconnecting…" }
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    return
                }
                delayMs = (delayMs * 2).coerceAtMost(15_000L)
            }
        }
    }

    @SuppressLint("MissingPermission") // Checked immediately before opening AudioRecord.
    private fun captureAudio() {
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
            main.post { if (running) ClapSession.problem = null }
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
                voiceWorker?.let { worker ->
                    worker.submit(block, heardMs)
                    if (heardMs % 200L == 0L) {
                        val rms = sqrt(block.sumOf { it.toDouble() * it } / block.size)
                        val level = when {
                            rms >= 1_500 -> 3
                            rms >= 500 -> 2
                            rms >= 150 -> 1
                            else -> 0
                        }
                        main.post {
                            if (voiceWorker === worker && ClapSession.voiceLevel != null) ClapSession.voiceLevel = level
                        }
                    }
                }
            }
        } finally {
            audio.release()
        }
    }

    private fun handleDoubleClap() {
        ClapSession.detections++
        if (!settings.clapEnabled || SystemClock.elapsedRealtime() - lastClapWake < 15_000) return
        val target = settings.target ?: return
        lastClapWake = SystemClock.elapsedRealtime()
        TvWake.request(this, target) { result -> Conversation.add("Double clap · $result") }
    }

    private fun handleVoice(heard: String, apps: Map<String, String>, trigger: VoiceTrigger) {
        if (!settings.voiceEnabled) return
        val phrase = SpokenTvCommands.clean(heard)
        if (phrase == "test voice") {
            Conversation.add("Voice test passed. Jarvis heard “${trigger.display}, test voice”.")
            return
        }
        val appPackage = apps[phrase] ?: phrase.takeIf { it.startsWith("launch ") }?.let {
            apps["open ${it.removePrefix("launch ")}"]
        }
        val command = SpokenTvCommands.request(phrase)
        val action = SpokenTvCommands.volume(phrase) ?: command?.remoteAction
        val report: (String) -> Unit = { message -> Conversation.add("Heard “${heard.take(90)}” · $message") }
        if (appPackage == null && action == null && command != TvRequest.Wake) {
            report("Try “go home”, “volume twelve”, or “turn the TV off”.")
            return
        }
        val target = settings.target ?: return report("Set up your TV in Jarvis Settings first.")
        val launch = action as? TvRemoteAction.Launch
        when {
            appPackage != null -> InstalledApps.launch(this, target, appPackage, report)
            launch != null && InstalledApps.paired(this, target) -> InstalledApps.launch(this, target, launch.appName, report)
            command == TvRequest.Wake -> TvWake.request(this, target, report)
            action != null -> {
                if (command == TvRequest.Standby) InstalledApps.cancelLaunch()
                TvRemote.request(this, target, action, report)
            }
        }
    }

    private inner class VoiceWorker(val apps: Map<String, String>, val trigger: VoiceTrigger) {
        private val blocks = ArrayBlockingQueue<VoiceBlock>(80)
        val thread = Thread(::recognize, "Jarvis offline voice")

        fun submit(samples: ShortArray, at: Long) {
            val block = VoiceBlock(samples.copyOf(), at)
            if (!blocks.offer(block)) {
                blocks.clear()
                blocks.offer(block)
            }
        }

        private fun recognize() {
            var started = false
            try {
                OfflineVoice.open(this@ClapService, trigger, apps.keys).use { recognizer ->
                    started = true
                    blocks.clear()
                    main.post {
                        if (voiceWorker === this) {
                            ClapSession.voiceStatus = "Offline voice ready"
                            ClapSession.voiceLevel = 0
                        }
                    }
                    var lastAt = -1L
                    while (!Thread.currentThread().isInterrupted) {
                        val block = blocks.take()
                        if (lastAt >= 0 && block.at - lastAt != 40L) recognizer.reset()
                        lastAt = block.at
                        recognizer.accept(block.samples)?.let { command ->
                            main.post { if (running && voiceWorker === this) handleVoice(command, apps, trigger) }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // The user paused listening or disabled voice.
            } catch (error: Exception) {
                voiceUnavailable(error, started)
            } catch (error: LinkageError) {
                voiceUnavailable(error, started)
            } catch (error: OutOfMemoryError) {
                voiceUnavailable(error, started)
            }
        }

        private fun voiceUnavailable(error: Throwable, started: Boolean) {
            val name = error.javaClass.simpleName
            if (started) Log.w("JarvisVoice", "Offline voice stopped ($name).")
            else Log.w("JarvisVoice", "Offline voice failed to start on API ${Build.VERSION.SDK_INT}.", error)
            val status = when (error) {
                is VoiceStartupException -> error.message.orEmpty()
                is LinkageError -> "Offline voice couldn’t load the speech library. ($name)"
                is OutOfMemoryError -> "Offline voice ran out of memory. Close other apps, then tap Pause and Listen."
                else -> "Offline voice couldn’t continue ($name). Tap Pause and Listen."
            }
            main.post {
                if (voiceWorker === this) {
                    voiceWorker = null
                    val retry = started || error is OutOfMemoryError
                    ClapSession.voiceStatus = if (retry) "Offline voice interrupted. Retrying in 15 seconds…" else status
                    if (retry) main.postDelayed({
                        if (running && settings.voiceEnabled && voiceWorker == null) refreshFeatures()
                    }, 15_000)
                    ClapSession.voiceLevel = null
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
        captureThread?.interrupt()
        main.removeCallbacksAndMessages(null)
        voiceWorker?.thread?.interrupt()
        voiceWorker = null
        wakeLock?.let { if (it.isHeld) it.release() }
        ClapSession.listening = false
        ClapSession.voiceStatus = null
        ClapSession.voiceLevel = null
        super.onDestroy()
    }

    private data class VoiceBlock(val samples: ShortArray, val at: Long)

    companion object {
        const val RELOAD = "reload"
        private const val STOP = "stop"
    }
}
