package com.home.rem.jarvis

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal class ClapDetector {
    private var previousSample = 0.0
    private var filteredSample = 0.0
    private var noiseFloor = 120.0
    private var firstClap = -1L
    private var lastTransient = -1_000L
    private var lastPair = -2_000L
    private var frames = 0

    fun accept(frame: ShortArray, nowMs: Long, sensitivity: Float): Boolean {
        var energy = 0.0
        var peak = 0.0
        for (sample in frame) {
            filteredSample = 0.86 * (filteredSample + sample - previousSample)
            previousSample = sample.toDouble()
            energy += filteredSample * filteredSample
            peak = max(peak, abs(filteredSample))
        }

        val rms = sqrt(energy / frame.size)
        val threshold = max(330.0, noiseFloor * (5.4 - 2.6 * sensitivity))
        val impulse = rms > threshold && peak > rms * 2.8
        frames++
        if (frames <= 30 || !impulse) {
            noiseFloor = 0.97 * noiseFloor + 0.03 * rms
        }
        if (frames <= 30 || !impulse) return false

        val gap = nowMs - lastTransient
        lastTransient = nowMs
        if (gap < 85 || nowMs - lastPair < 1_200) return false

        if (firstClap >= 0 && nowMs - firstClap in 125..550) {
            firstClap = -1
            lastPair = nowMs
            return true
        }
        if (firstClap < 0 || nowMs - firstClap > 550) firstClap = nowMs
        return false
    }
}
