package com.home.rem.jarvis

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class ClapDetectorTest {
    @Test
    fun countsOneClapPairAndSuppressesAnImmediateRepeat() {
        val frames = mapOf(400 to clap(), 620 to clap(27), 850 to clap(), 1_050 to clap(27))
        assertEquals(1, countPairs(frames))
    }

    @Test
    fun ignoresAnIsolatedClapAnEchoAndClapsOutsideTheWindow() {
        assertEquals(0, countPairs(mapOf(400 to clap())))
        assertEquals(0, countPairs(mapOf(400 to clap(), 490 to clap(27))))
        assertEquals(0, countPairs(mapOf(400 to clap(), 1_100 to clap(27))))
    }

    @Test
    fun rejectsClicksAndLowFrequencyKnocksAtTheRightCadence() {
        val click = ShortArray(160).apply { this[40] = 28_000 }
        val knock = ShortArray(160) { index ->
            (22_000 * sin(2 * PI * 240 * index / 16_000) * exp(-index / 38.0)).toInt().toShort()
        }
        assertEquals(0, countPairs(mapOf(400 to click, 620 to click)))
        assertEquals(0, countPairs(mapOf(400 to knock, 620 to knock)))
    }

    @Test
    fun rejectsSharpOnsetsThatContinueAsLoudAudio() {
        val bursts = buildMap {
            for (start in listOf(400, 620)) {
                put(start, clap())
                for (frame in 1..9) put(start + frame * 10, steadySound(3_000))
            }
        }
        assertEquals(0, countPairs(bursts))
    }

    @Test
    fun rejectsTwoImpactsThatArePartOfAContinuingGroup() {
        assertEquals(0, countPairs(mapOf(400 to clap(), 620 to clap(27), 700 to clap(45))))
    }

    @Test
    fun detectsTwoClapsAboveSteadyRoomNoise() {
        val room = steadySound(450)
        val frames = mapOf(400 to clap(27), 650 to clap(45)).mapValues { (_, burst) ->
            ShortArray(room.size) { (room[it] + burst[it]).toShort() }
        }
        assertEquals(1, countPairs(frames, room))
    }

    private fun clap(seed: Int = 11): ShortArray {
        val random = Random(seed)
        return ShortArray(160) { index ->
            val offset = index - 32
            if (offset !in 0..75) 0
            else {
                val time = offset / 16_000.0
                val pressure = 0.56 * sin(2 * PI * 1_180 * time) + 0.37 * sin(2 * PI * 2_340 * time) +
                    random.nextDouble(-0.28, 0.28)
                (pressure * 31_000 * exp(-offset / 19.0)).toInt().toShort()
            }
        }
    }

    private fun steadySound(amplitude: Int) = ShortArray(160) { index ->
        val time = index / 16_000.0
        (amplitude * (sin(2 * PI * 300 * time) + 0.5 * sin(2 * PI * 1_300 * time))).toInt().toShort()
    }

    private fun countPairs(events: Map<Int, ShortArray>, background: ShortArray = steadySound(80)): Int {
        val detector = ClapDetector()
        return (10..1_500 step 10).count { ms ->
            detector.accept(events[ms] ?: background, ms.toLong(), 0.4f)
        }
    }
}
