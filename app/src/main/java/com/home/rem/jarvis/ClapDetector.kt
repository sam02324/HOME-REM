package com.home.rem.jarvis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal class ClapDetector {
    private var previousSample = 0.0
    private var broadBand = 0.0
    private var highBand = 0.0
    private var noiseFloor = 110.0
    private var previousRms = 0.0
    private var frames = 0
    private var pending: Clap? = null
    private var quietFrames = 0
    private var firstClap: Clap? = null
    private var pairFinishedAt: Long? = null
    private var lastPair = -2_000L

    // Input is 10 ms of 16 kHz mono PCM, as captured by ClapService.
    fun accept(frame: ShortArray, nowMs: Long, sensitivity: Float): Boolean {
        val sound = measure(frame)
        val lastRms = previousRms
        previousRms = sound.rms
        frames++

        val level = sensitivity.coerceIn(0f, 1f)
        val threshold = max(820.0 - 470.0 * level, noiseFloor * (6.6 - 2.9 * level))
        val sudden = sound.rms >= threshold && sound.rms >= lastRms * (2.35 - 0.55 * level)

        // Avoid treating two peaks in a continuing burst of typing or other impacts as a finished pair.
        val finished = pairFinishedAt
        if (finished != null) {
            if (sudden) {
                pairFinishedAt = null
            } else if (nowMs - finished >= 105) {
                pairFinishedAt = null
                lastPair = finished
                return true
            }
        }

        val candidate = pending
        if (candidate != null) {
            val fade = max(noiseFloor * 2.2, candidate.rms * 0.33)
            quietFrames = if (sound.rms <= fade) quietFrames + 1 else 0
            if (nowMs - candidate.atMs > 50) {
                pending = null
                trackNoise(sound.rms)
            } else if (quietFrames >= 2) {
                pending = null
                matchPair(candidate)
            }
            return false
        }

        val hasClapOnset = frames > 35 && nowMs - lastPair >= 1_200 && sudden &&
            sound.peak >= sound.rms * 2.7 && sound.brightness >= 0.38 && sound.activeSamples >= 13
        if (hasClapOnset && hasClapSpectrum(frame, level)) {
            pending = Clap(nowMs, sound.rms, sound.brightness)
            quietFrames = 0
        } else {
            if (sudden && nowMs - (firstClap?.atMs ?: nowMs) > 80) firstClap = null
            trackNoise(sound.rms)
        }
        return false
    }

    private fun trackNoise(rms: Double) {
        val weight = if (frames <= 35 || rms > noiseFloor) 0.09 else 0.025
        val boundedRms = min(rms, noiseFloor * 3 + 150)
        noiseFloor = max(45.0, noiseFloor + weight * (boundedRms - noiseFloor))
    }

    private fun measure(frame: ShortArray): Sound {
        var broadEnergy = 0.0
        var highEnergy = 0.0
        var peak = 0.0
        var activeSamples = 0
        val activeThreshold = max(280.0, noiseFloor * 3.0)
        for (sample in frame) {
            val change = sample - previousSample
            previousSample = sample.toDouble()
            broadBand = 0.86 * (broadBand + change)
            highBand = 0.53 * (highBand + change)
            broadEnergy += broadBand * broadBand
            highEnergy += highBand * highBand
            peak = max(peak, abs(broadBand))
            if (abs(highBand) >= activeThreshold) activeSamples++
        }
        return Sound(sqrt(broadEnergy / frame.size), peak, sqrt(highEnergy / max(1.0, broadEnergy)), activeSamples)
    }

    private fun hasClapSpectrum(frame: ShortArray, sensitivity: Float): Boolean {
        // At 16 kHz, a 160-sample frame has 100 Hz bins. Only check the spectrum of candidate peaks.
        val windowed = DoubleArray(frame.size) { frame[it] * taper[it] }
        var low = 0.0
        var middle = 0.0
        var total = 0.0
        for (bin in 1..79) {
            val coefficient = binCoefficients[bin]
            var previous = 0.0
            var beforePrevious = 0.0
            for (sample in windowed) {
                val current = sample + coefficient * previous - beforePrevious
                beforePrevious = previous
                previous = current
            }
            val energy = previous * previous + beforePrevious * beforePrevious - coefficient * previous * beforePrevious
            total += energy
            if (bin < 5) low += energy
            if (bin in 5..32) middle += energy
        }
        return middle >= total * (0.74 - 0.14 * sensitivity) && low <= total * (0.105 + 0.09 * sensitivity)
    }

    private fun matchPair(second: Clap) {
        val first = firstClap
        val separation = if (first == null) Long.MAX_VALUE else second.atMs - first.atMs
        // A close echo cannot complete a pair or restart its timing window.
        if (separation < 145) return
        val matches = first != null && separation <= 520 &&
            max(first.rms, second.rms) <= min(first.rms, second.rms) * 3.8 &&
            abs(first.brightness - second.brightness) <= 0.26
        firstClap = if (matches) null else second
        if (matches) pairFinishedAt = second.atMs
    }

    private data class Sound(val rms: Double, val peak: Double, val brightness: Double, val activeSamples: Int)
    private data class Clap(val atMs: Long, val rms: Double, val brightness: Double)

    private companion object {
        const val FRAME_SAMPLES = 160
        val taper = DoubleArray(FRAME_SAMPLES) { 0.62 - 0.38 * cos(2 * PI * it / (FRAME_SAMPLES - 1)) }
        val binCoefficients = DoubleArray(FRAME_SAMPLES / 2) { 2 * cos(2 * PI * it / FRAME_SAMPLES) }
    }
}
