package org.petalos.assistant.voice

import android.content.Context
import java.io.File

/** Optional offline Supertonic 3 candidate; shares the existing verified ORT C bridge. */
class SupertonicTtsEngine(
    private val context: Context,
    private val voice: String = currentVoice(context),
    private val steps: Int = 8
) : TtsEngine {
    companion object {
        /** The 10 preset voice profiles shipped with the pinned Supertonic 3 pack. */
        val VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
        fun currentVoice(context: Context): String {
            val saved = context.getSharedPreferences("assistant", Context.MODE_PRIVATE).getString("supertonic_voice", "M1")
            return if (saved in VOICES) saved!! else "M1"
        }
    }
    @Volatile private var handle = 0L
    override fun load() {
        check(org.petalos.assistant.BuildConfig.HAS_SUPERTONIC) { "This build does not include Supertonic speech" }
        check(voice in VOICES) { "Unknown Supertonic voice preset" }
        org.petalos.assistant.ModelPacks(context).verify("supertonic")
        try {
            System.loadLibrary("petal_supertonic")
            handle = nativeLoad(File(context.filesDir, "supertonic").path.toByteArray(Charsets.UTF_8), voice.toByteArray(Charsets.UTF_8))
        } catch (e: LinkageError) { throw IllegalStateException("Supertonic runtime could not load. Install the updated app.", e) }
        check(handle != 0L)
    }
    override fun synthesize(text: String, consume: (FloatArray, Int) -> Unit) {
        check(handle != 0L)
        val samples = nativeSynthesize(handle, text.toByteArray(Charsets.UTF_8), steps)
        check(samples.isNotEmpty() && samples.all { it.isFinite() }) { "Supertonic returned invalid audio" }
        consume(samples, 44100)
    }
    override fun stop() { handle.takeIf { it != 0L }?.let(::nativeStop) }
    override fun close() { val old = handle; handle = 0; if (old != 0L) nativeClose(old) }
    private external fun nativeLoad(folder: ByteArray, voice: ByteArray): Long
    private external fun nativeSynthesize(handle: Long, text: ByteArray, steps: Int): FloatArray
    private external fun nativeStop(handle: Long)
    private external fun nativeClose(handle: Long)
}
