package org.petalos.assistant.voice

import android.content.Context
import java.io.File
import org.petalos.assistant.*

object NativeChatterbox {
    init { System.loadLibrary("petal_chatterbox") }
    external fun create(root: String, reference: String): Long
    external fun generate(handle: Long, text: String): FloatArray
    external fun stop(handle: Long)
    external fun destroy(handle: Long)
}

/** Optional larger autoregressive voice. No implicit downloads or hosted synthesis. */
class ChatterboxTtsEngine(private val context: Context) : TtsEngine {
    @Volatile private var handle = 0L
    override fun load() {
        check(BuildConfig.HAS_CHATTERBOX) { "This APK does not include expressive speech." }
        ModelPacks(context).verify("chatterbox")
        val root = File(context.filesDir, "chatterbox")
        for ((asset, target) in listOf("chatterboxcpp.json" to "chatterboxcpp.json", "voices/chatterbox-reference.wav" to "reference.wav")) {
            context.assets.open(asset).use { input -> File(root, target).outputStream().use { input.copyTo(it) } }
        }
        handle = NativeChatterbox.create(root.absolutePath, File(root, "reference.wav").absolutePath)
        check(handle != 0L) { "Could not load expressive voice" }
    }
    override fun synthesize(text: String, consume: (FloatArray, Int) -> Unit) {
        val audio = NativeChatterbox.generate(handle, SpeechText.prepare(text))
        check(audio.isNotEmpty() && audio.all { it.isFinite() }) { "Expressive voice returned invalid audio" }
        consume(audio, 24000)
    }
    override fun stop() { if (handle != 0L) NativeChatterbox.stop(handle) }
    override fun close() { val current = handle; handle = 0; if (current != 0L) NativeChatterbox.destroy(current) }
}
