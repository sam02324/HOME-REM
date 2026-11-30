package com.home.rem.jarvis

import android.view.KeyEvent

internal sealed interface TvRemoteAction {
    val label: String

    data class SetVolume(val level: Int) : TvRemoteAction {
        override val label get() = "Set volume to $level"
    }

    enum class Key(val code: Int, override val label: String) : TvRemoteAction {
        Standby(KeyEvent.KEYCODE_SLEEP, "Turn off the TV"),
        Pause(KeyEvent.KEYCODE_MEDIA_PAUSE, "Pause playback"),
        Play(KeyEvent.KEYCODE_MEDIA_PLAY, "Resume playback"),
        VolumeUp(KeyEvent.KEYCODE_VOLUME_UP, "Raise the volume"),
        VolumeDown(KeyEvent.KEYCODE_VOLUME_DOWN, "Lower the volume"),
        Mute(KeyEvent.KEYCODE_VOLUME_MUTE, "Toggle mute"),
        Home(KeyEvent.KEYCODE_HOME, "Go to the TV home screen"),
        Back(KeyEvent.KEYCODE_BACK, "Go back"),
        Up(KeyEvent.KEYCODE_DPAD_UP, "Move up"),
        Down(KeyEvent.KEYCODE_DPAD_DOWN, "Move down"),
        Left(KeyEvent.KEYCODE_DPAD_LEFT, "Move left"),
        Right(KeyEvent.KEYCODE_DPAD_RIGHT, "Move right"),
        Select(KeyEvent.KEYCODE_DPAD_CENTER, "Select"),
    }

    enum class Launch(val appName: String, val link: String) : TvRemoteAction {
        Netflix("Netflix", "netflix://"),
        YouTube("YouTube", "vnd.youtube://"),
        PrimeVideo("Prime Video", "https://app.primevideo.com");

        override val label get() = "Open $appName"
    }
}
