package org.petalos.assistant
import org.petalos.assistant.voice.SpeechLevel
import org.junit.Assert.*
import org.junit.Test
class SpeechLevelTest {
    @Test fun liftsQuietSpeechWithPeakHeadroom() {
        val quiet = FloatArray(24000) { if (it % 2 == 0) .025f else -.025f }
        val lifted = SpeechLevel().apply(quiet, 1f)
        assertEquals(.18f, kotlin.math.abs(lifted.last()), .005f)
        assertTrue(lifted.all { kotlin.math.abs(it) <= .95f })
        val loud = SpeechLevel().apply(FloatArray(1000) { 1f }, 1.5f)
        assertTrue(loud.all { kotlin.math.abs(it) <= .95f })
    }
    @Test fun preservesSilenceAndRejectsNonFinitePcm() {
        assertTrue(SpeechLevel().apply(FloatArray(1000), 1f).all { it == 0f })
        assertTrue(SpeechLevel().apply(floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY), 1f).all { it == 0f })
    }
}
