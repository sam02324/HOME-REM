package com.home.rem.jarvis

import org.junit.Assert.assertEquals
import org.junit.Test

class ClapDetectorTest {
    @Test
    fun countsOnePairAndSuppressesAnImmediateRepeat() {
        assertEquals(1, countPairs(400, 620, 850, 1_050))
    }

    @Test
    fun ignoresAnIsolatedClapAndClapsOutsideTheWindow() {
        assertEquals(0, countPairs(400))
        assertEquals(0, countPairs(400, 1_100))
    }

    private fun countPairs(vararg transients: Int): Int {
        val detector = ClapDetector()
        val quiet = ShortArray(160) { if (it % 2 == 0) 65 else -65 }
        val impulsive = quiet.copyOf().apply {
            for (sample in 30..33) this[sample] = if (sample % 2 == 0) 20_000 else -20_000
        }
        return (10..1_500 step 10).count { ms ->
            detector.accept(if (ms in transients) impulsive else quiet, ms.toLong(), 0.5f)
        }
    }
}
