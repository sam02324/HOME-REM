package com.home.rem.jarvis

import android.Manifest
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

internal object ClapSession {
    var listening by mutableStateOf(false)
    var detections by mutableStateOf(0)
    var problem by mutableStateOf<String?>(null)
    var wakeFeedback by mutableStateOf<String?>(null)
    var voiceStatus by mutableStateOf<String?>(null)
    var sensitivity by mutableStateOf(0.4f)
        private set

    @Volatile var sampleSensitivity = 0.4f
        private set

    fun adjust(value: Float) {
        sensitivity = value
        sampleSensitivity = value
    }
}

class ClapService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val wakeSettings by lazy { WakeSettings(this) }
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        try {
            val notification = notification(wakeSettings.voiceEnabled)
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(1, notification)
            }
            val power = getSystemService(PowerManager::class.java)
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:clap-test").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L)
            }
        } catch (_: SecurityException) {
            ClapSession.problem = "Allow microphone access and start the test from the open app."
            stopSelf()
            return START_NOT_STICKY
        }

        ClapSession.problem = null
        ClapSession.wakeFeedback = null
        ClapSession.voiceStatus = if (wakeSettings.voiceEnabled) "Loading offline voice…" else null
        ClapSession.detections = 0
        ClapSession.listening = true
        running = true
        Thread(::capture, "Jarvis microphone").start()
        return START_NOT_STICKY
    }

    private fun capture() {
        var voice: OfflineVoice? = null
        try {
            check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            if (wakeSettings.voiceEnabled) voice = startVoice()
            if (!running) return
            val rate = 16_000
            val channels = AudioFormat.CHANNEL_IN_MONO
            val format = AudioFormat.ENCODING_PCM_16BIT
            val minimum = AudioRecord.getMinBufferSize(rate, channels, format)
            check(minimum > 0)
            val audio = AudioRecord(MediaRecorder.AudioSource.MIC, rate, channels, format, maxOf(minimum, 3_200))
            try {
                if (!running) return
                check(audio.state == AudioRecord.STATE_INITIALIZED)
                audio.startRecording()
                check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val detector = ClapDetector()
                val frame = ShortArray(rate / 100)
                val deadline = SystemClock.elapsedRealtime() + 60 * 60 * 1000L
                var offset = 0
                var heardMs = 0L
                while (running && SystemClock.elapsedRealtime() < deadline) {
                    val read = audio.read(frame, offset, frame.size - offset)
                    check(read > 0)
                    offset += read
                    if (offset == frame.size) {
                        offset = 0
                        heardMs += 10
                        if (detector.accept(frame, heardMs, ClapSession.sampleSensitivity)) {
                            main.post {
                                if (running) handleDoubleClap()
                            }
                        }
                        voice?.let { listener ->
                            try {
                                listener.accept(frame)?.let { command ->
                                    main.post { if (running) handleVoice(command) }
                                }
                            } catch (_: RuntimeException) {
                                runCatching { listener.close() }
                                voice = null
                                main.post { if (running) ClapSession.voiceStatus = "Voice stopped. Clap detection is still running." }
                            }
                        }
                    }
                }
                main.post { if (running) stopSelf() }
            } finally {
                audio.release()
            }
        } catch (_: RuntimeException) {
            main.post {
                if (running) {
                    ClapSession.problem = "Jarvis could not read the microphone. Close other apps using it and try again."
                    stopSelf()
                }
            }
        } finally {
            runCatching { voice?.close() }
        }
    }

    private fun startVoice(): OfflineVoice? {
        val recognizer = runCatching { OfflineVoice.open(this) }.getOrNull()
        main.post {
            if (running) ClapSession.voiceStatus = if (recognizer != null) "Offline voice is listening."
                else "Offline voice couldn't start. Clap detection is still running."
        }
        return recognizer
    }

    private fun handleDoubleClap() {
        ClapSession.detections++
        if (!wakeSettings.clapEnabled) return
        val target = wakeSettings.target ?: return
        TvWake.request(this, target) { result ->
            if (running) ClapSession.wakeFeedback = result
        }
    }

    private fun handleVoice(command: VoiceCommand) {
        if (!wakeSettings.voiceEnabled) return
        val target = wakeSettings.target ?: return
        val status: (String) -> Unit = { message -> if (running) ClapSession.wakeFeedback = message }
        when (command) {
            VoiceCommand.Wake -> TvWake.request(this, target, status)
            VoiceCommand.Standby -> TvStandby.request(this, target, status)
        }
    }

    private fun notification(voiceEnabled: Boolean): Notification {
        val channel = "clap_test"
        val manager = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "Clap test", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), pendingFlags)
        val stop = PendingIntent.getService(this, 1, Intent(this, ClapService::class.java).setAction(STOP), pendingFlags)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (voiceEnabled) "Jarvis is listening for claps and voice commands" else "Jarvis is listening for double claps")
            .setContentText("TV controls")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        ClapSession.listening = false
        ClapSession.voiceStatus = null
        super.onDestroy()
    }

    private companion object {
        const val STOP = "stop"
    }
}
