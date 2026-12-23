package io.github.tommo1818.t3talkie

import org.junit.Assert.*
import org.junit.Test

class SpeechEndTest {
    /** Feeds 40 ms steps and returns when it stopped, in ms. */
    private fun run(end: SpeechEnd, level: (Long) -> Double): Long {
        var t = 0L
        while (t < 90_000) { t += 40; if (end.done(level(t), 40)) return t }
        return t
    }

    @Test fun silenceEndsAtTheWait() = assertEquals(8_000, run(SpeechEnd(8_000, 1_600)) { 60.0 })
    @Test fun steadyTrafficIsSilence() = assertEquals(8_000, run(SpeechEnd(8_000, 1_600)) { 900.0 + it % 200 })
    @Test fun waitsForAPauseAfterTalking() {
        val t = run(SpeechEnd(8_000, 1_600)) { if (it in 2_000..12_000) 3_000.0 else 100.0 }
        assertTrue("$t", t in 13_500..13_700)
    }
    @Test fun aShortPauseDoesNotCutYouOff() {
        val t = run(SpeechEnd(8_000, 1_600)) { if (it in 1_000..3_000 || it in 4_200..6_000) 3_000.0 else 100.0 }
        assertTrue("$t", t > 7_000)
    }
    @Test fun aClickIsNotSpeech() = assertEquals(8_000, run(SpeechEnd(8_000, 1_600)) { if (it == 2_000L) 9_000.0 else 100.0 })
}
