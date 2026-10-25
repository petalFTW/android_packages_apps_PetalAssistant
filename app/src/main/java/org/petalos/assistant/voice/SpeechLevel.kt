package org.petalos.assistant.voice

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.math.sign

/** Phrase-level levelling with a soft peak limiter; media volume is untouched. */
class SpeechLevel {
    private var previous = 1f
    fun apply(input: FloatArray, level: Float): FloatArray {
        var energy = 0.0; var voiced = 0; var peak = 0f
        input.forEach { sample -> if (sample.isFinite()) { peak = maxOf(peak, abs(sample)); if (abs(sample) > .008f) { energy += sample.toDouble() * sample; voiced++ } } }
        if (voiced == 0 || peak == 0f) return input.map { if (it.isFinite()) it else 0f }.toFloatArray()
        val rms = sqrt(energy / voiced).toFloat()
        val desired = (.18f / rms * level.coerceIn(.65f, 1.5f)).coerceIn(.6f, 8f)
        val start = previous
        val output = FloatArray(input.size) { i ->
            val gain = start + (desired - start) * (i / 512f).coerceAtMost(1f)
            if (input[i].isFinite()) {
                val sample = input[i] * gain
                if (abs(sample) <= .75f) sample else sign(sample) * (.75f + .2f * tanh((abs(sample) - .75f) / .2f))
            } else 0f
        }
        previous = desired
        return output
    }
}
