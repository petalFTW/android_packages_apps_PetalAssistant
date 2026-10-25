package org.petalos.assistant.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import ai.moonshine.voice.*
import java.io.File
import java.io.Closeable
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.Protocol

interface TtsEngine : Closeable {
    fun load()
    fun synthesize(text: String, consume: (FloatArray, Int) -> Unit)
    fun stop()
}

class KokoroTtsEngine(private val context: Context) : TtsEngine {
    private val root = File(context.filesDir, "kokoro")
    private val engine = TextToSpeech(context).language("en_us").voice("kokoro_af_heart").modelsFrom(root)
        .options(listOf(TranscriberOption("tts_root", root.absolutePath)))
    override fun load() {
        val spec = ModelSpec.tts("en_us", "kokoro_af_heart")
        // Explicit benchmark setup is the only operation that may download assets.
        org.petalos.assistant.ModelPacks(context).verify("kokoro")
        engine.load()
        root.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.forEach { file ->
            val hash = file.inputStream().use { java.security.DigestInputStream(it, MessageDigest.getInstance("SHA-256")).use { stream ->
                val buffer = ByteArray(65536)
                while (stream.read(buffer) >= 0) {}
                stream.messageDigest.digest()
            } }.joinToString("") { "%02x".format(it) }
            Log.i("PetalBench", "kokoro_asset=${file.relativeTo(root)} bytes=${file.length()} sha256=$hash")
        }
    }
    override fun synthesize(text: String, consume: (FloatArray, Int) -> Unit) {
        // Cap unpunctuated clauses so first PCM does not wait for a long sentence.
        text.trim().split(Regex("\\s+")).chunked(12).forEach { words ->
            engine.pushText(words.joinToString(" "))
            engine.flush()
        }
        engine.endInput()
        while (engine.isStreaming) {
            val chunk = engine.nextChunk() ?: continue
            consume(chunk.samples, chunk.sampleRateHz)
        }
    }
    override fun stop() { engine.stop() }
    override fun close() { engine.close() }
}

/** Higher quality local flow-matching voice; preset references are compiled into the runtime. */
class ZipVoiceTtsEngine(private val context: Context) : TtsEngine {
    private val root = File(context.filesDir, "zipvoice")
    private val pronunciation = org.petalos.assistant.SpeechPronunciation(
        context.assets.open("voices/pronunciations.txt").bufferedReader().use { it.readText() })
    private val engine = TextToSpeech(context).language("en_us").voice("zipvoice_english_female").modelsFrom(root)
        .options(listOf(TranscriberOption("tts_root", root.absolutePath), TranscriberOption("zipvoice_num_step", "8")))
    override fun load() {
        org.petalos.assistant.ModelPacks(context).verify("zipvoice")
        engine.load()
    }
    override fun synthesize(text: String, consume: (FloatArray, Int) -> Unit) {
        var remaining = text.trim()
        while (remaining.isNotEmpty()) {
            val size = org.petalos.assistant.SpeechChunks.next(remaining, true, 24, 320) ?: break
            val sentence = pronunciation.prepare(org.petalos.assistant.SpeechText.prepare(remaining.take(size)))
            remaining = remaining.drop(size).trimStart()
            if (sentence.isEmpty()) continue
            engine.pushText(sentence)
            engine.flush()
            engine.endInput()
            var rate = 24000
            while (engine.isStreaming) {
                val chunk = engine.nextChunk() ?: continue
                rate = chunk.sampleRateHz
                consume(chunk.samples, rate)
            }
            val pause = org.petalos.assistant.SpeechText.pauseMs(sentence)
            if (pause > 0) consume(FloatArray(rate * pause / 1000), rate)
        }
    }

    override fun stop() { engine.stop() }
    override fun close() { engine.close() }
}

class MoonshineStt(private val context: Context, partial: (String) -> Unit, final: (String) -> Unit, private val error: (String) -> Unit = {}) : Closeable {
    private val medium = context.getSharedPreferences("assistant", Context.MODE_PRIVATE).getBoolean("stt_medium", false)
    private val arch = if (medium) JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING else JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING
    private val root = File(context.filesDir, if (medium) "moonshine-medium" else "moonshine-tiny")
    private val engine = MicTranscriber(context).language("en")
        .modelArch(arch).modelsFrom(root)
        .callbacksOnMainThread(false)
        .onError { error(it.message ?: "Microphone failed") }
    private data class RecognisedLine(val start: Float, val text: String)
    private val lines = linkedMapOf<Long, RecognisedLine>()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val recordingCheck = object : Runnable {
        override fun run() {
            if (!engine.isRunning) return
            if (android.os.Build.VERSION.SDK_INT >= 29 && context.getSystemService(android.media.AudioManager::class.java)
                    .activeRecordingConfigurations.any { it.clientAudioSessionId > 0 && it.isClientSilenced }) {
                error("Android has blocked the microphone. Stop other recording apps, then try again.")
            } else handler.postDelayed(this, 1000)
        }
    }
    init {
        engine.addListener { event ->
            val line = when (event) {
                is TranscriptEvent.LineTextChanged -> event.line
                is TranscriptEvent.LineCompleted -> event.line
                else -> null
            }
            if (line != null) {
                // Keep text only, rather than retaining optional raw line audio.
                lines[line.id] = RecognisedLine(line.startTime, line.text.orEmpty().trim())
                val text = lines.values.sortedBy { it.start }.joinToString(" ") { it.text }.trim()
                partial(text)
                if (event is TranscriptEvent.LineCompleted) final(text)
            }
        }
    }
    fun load() {
        org.petalos.assistant.ModelPacks(context).verify(if (medium) "moonshine.medium" else "moonshine")
        engine.loadFromFiles(root.absolutePath, arch)
        engine.setKeyterms(listOf("Syn", "petalOS"))
    }
    fun start() { engine.start(); handler.postDelayed(recordingCheck, 1000) }
    fun stop() { handler.removeCallbacks(recordingCheck); engine.stop() }
    override fun close() { handler.removeCallbacks(recordingCheck); engine.close() }
}

fun benchmarkKokoro(context: Context) {
    KokoroTtsEngine(context).use { tts ->
        val loadStart = SystemClock.elapsedRealtime()
        tts.load()
        Log.i("PetalBench", "kokoro_setup_load_ms=${SystemClock.elapsedRealtime() - loadStart}")
        for (words in listOf(5, 20, 100)) {
            val text = (1..words).joinToString(" ") { "hello" } + "."
            val start = SystemClock.elapsedRealtime()
            var first = true
            var audioSeconds = 0.0
            tts.synthesize(text) { samples, rate ->
                if (first) { first = false; Log.i("PetalBench", "kokoro_words=$words ttfa_ms=${SystemClock.elapsedRealtime() - start}") }
                audioSeconds += samples.size.toDouble() / rate
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            Log.i("PetalBench", "kokoro_words=$words elapsed_ms=$elapsed audio_seconds=$audioSeconds rtf=${elapsed / 1000.0 / audioSeconds}")
        }
    }
}
