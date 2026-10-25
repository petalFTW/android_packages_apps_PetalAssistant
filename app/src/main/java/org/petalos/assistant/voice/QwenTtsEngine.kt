package org.petalos.assistant.voice

import android.content.Context
import java.io.File

/** Offline, instruction-conditioned high-tier voice. The model pack is separate from the APK. */
class QwenTtsEngine(private val context: Context, private val threads: Int = 6, private val seed: Long = -1) : TtsEngine {
    fun interface AudioSink { fun onAudio(samples: FloatArray, rate: Int) }
    @Volatile private var handle = 0L
    private val style = context.assets.open("voices/qwen-style.txt").bufferedReader().use { it.readText().trim() }
    override fun load() {
        check(org.petalos.assistant.BuildConfig.HAS_QWEN_TTS) { "This build does not include Qwen speech" }
        org.petalos.assistant.ModelPacks(context).verify("qwen.tts")
        try {
            System.loadLibrary("petal_qwen_tts")
            handle = nativeLoad(File(context.filesDir, "qwen-tts").path, threads)
        } catch (e: LinkageError) {
            throw IllegalStateException("Qwen speech runtime could not load. Install the updated Petal app.", e)
        }
        check(handle != 0L) { "Qwen speech could not load" }
    }
    override fun synthesize(text: String, consume: (FloatArray, Int) -> Unit) {
        check(handle != 0L)
        // Generate the bounded phrase before playback to avoid slow-model gaps.
        nativeSynthesize(handle, text.toByteArray(Charsets.UTF_8), style.toByteArray(Charsets.UTF_8), seed, AudioSink { samples, hz ->
            check(samples.all { it.isFinite() }) { "Qwen returned invalid audio" }
            check(hz == 24000) { "Unexpected Qwen sample rate" }
            check(samples.isNotEmpty()) { "Qwen returned no audio" }
            consume(samples, hz)
        })
    }
    override fun stop() { handle.takeIf { it != 0L }?.let(::nativeStop) }
    override fun close() { val old = handle; handle = 0L; if (old != 0L) nativeClose(old) }
    private external fun nativeLoad(folder: String, threads: Int): Long
    private external fun nativeSynthesize(handle: Long, text: ByteArray, style: ByteArray, seed: Long, sink: AudioSink)
    private external fun nativeStop(handle: Long)
    private external fun nativeClose(handle: Long)
}
