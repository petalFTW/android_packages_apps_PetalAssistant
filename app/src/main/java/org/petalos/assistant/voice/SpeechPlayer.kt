package org.petalos.assistant.voice

import android.content.Context
import android.media.*
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Independent synthesis/playback workers: a short PCM queue keeps one continuous track fed. */
class SpeechPlayer(private val context: Context, private val state: (Boolean) -> Unit, private val error: (String) -> Unit, private val onSpoken: (Int) -> Unit = {}) {
    private data class Part(val epoch: Long, val text: String?, val done: () -> Unit, val release: Boolean = false, val prepare: Boolean = false)
    private data class Audio(val epoch: Long, val samples: FloatArray?, val rate: Int = 0, val done: () -> Unit = {}, val chars: Int = 0)
    private val synthesis = Executors.newSingleThreadExecutor()
    private val playback = Executors.newSingleThreadExecutor()
    private val stopper = Executors.newSingleThreadExecutor()
    // Text is cheap: allow the entire bounded model reply to wait for speech.
    // Keep expensive PCM buffered separately at just three chunks. Include room
    // for the end marker so fast generation cannot prematurely cancel playback.
    private val textQueue = LinkedBlockingQueue<Part>(1024)
    private val pcmQueue = LinkedBlockingQueue<Audio>(3)
    private val epoch = AtomicLong()
    private val lifecycle = Any()
    @Volatile private var tts: TtsEngine? = null
    private var ttsModel = ""
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stopTask: java.util.concurrent.Future<*>? = null
    @Volatile private var closed = false
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) { cancel(); error("Speech stopped because another app took audio focus.") } }.build()
    private fun offerAudio(item: Audio) {
        while (!closed && item.epoch == epoch.get() && !pcmQueue.offer(item, 100, TimeUnit.MILLISECONDS)) { /* bounded backpressure */ }
    }
    init {
        synthesis.execute {
            try {
                while (!closed) {
                    val part = textQueue.take()
                    if (part.epoch != epoch.get()) continue
                    stopTask?.get()
                    if (part.release) { synchronized(lifecycle) { runCatching { tts?.close() }; tts = null }; continue }
                    if (part.text == null && !part.prepare) { offerAudio(Audio(part.epoch, null, done = part.done)); continue }
                    try {
                        val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
                        val selected = prefs.getString("tts_engine", if (prefs.getBoolean("tts_quality", false)) "zipvoice" else "kokoro")!!
                        val selectedKey = if (selected == "supertonic") "supertonic:${SupertonicTtsEngine.currentVoice(context)}" else selected
                        if (tts != null && selectedKey != ttsModel) synchronized(lifecycle) { tts?.close(); tts = null }
                        if (tts == null) {
                            val candidate: TtsEngine = when (selected) {
                                "chatterbox" -> ChatterboxTtsEngine(context)
                                "supertonic" -> SupertonicTtsEngine(context)
                                "qwen" -> QwenTtsEngine(context)
                                "zipvoice" -> ZipVoiceTtsEngine(context)
                                else -> KokoroTtsEngine(context)
                            }
                            try { candidate.load(); tts = candidate; ttsModel = selectedKey } catch (e: Exception) { candidate.close(); throw e }
                        }
                        if (part.epoch != epoch.get()) continue
                        if (part.prepare) { part.done(); continue }
                        val chars = part.text!!.length
                        tts!!.synthesize(part.text!!) { samples, rate ->
                            if (part.epoch == epoch.get()) offerAudio(Audio(part.epoch, samples, rate, chars = chars))
                        }
                    } catch (e: Exception) { if (part.epoch == epoch.get()) error(e.message ?: "Speech synthesis failed") }
                }
            } catch (_: InterruptedException) { /* shutdown */ }
            finally { runCatching { stopTask?.get(); synchronized(lifecycle) { tts?.close(); tts = null } } }
        }
        playback.execute {
            var activeEpoch = -1L
            var sampleRate = 0
            var writtenFrames = 0L
            var spokenChars = 0
            var levelling = SpeechLevel()
            var deferred: Audio? = null
            fun release() {
                track?.let { runCatching { it.pause(); it.flush(); it.release() } }; track = null
                audio.abandonAudioFocusRequest(focus); activeEpoch = -1; writtenFrames = 0; spokenChars = 0; levelling = SpeechLevel(); state(false)
            }
            try {
                while (!closed) {
                    var pcm = deferred ?: pcmQueue.poll(100, TimeUnit.MILLISECONDS)
                    deferred = null
                    if (track != null && activeEpoch != epoch.get()) release()
                    if (pcm == null || pcm.epoch != epoch.get()) continue
                    if (pcm.samples == null) {
                        val output = track
                        if (output != null) {
                            val remaining = (writtenFrames - (output.playbackHeadPosition.toLong() and 0xffffffffL)).coerceAtLeast(0)
                            val deadline = android.os.SystemClock.elapsedRealtime() + remaining * 1000 / sampleRate.coerceAtLeast(1) + 2000
                            while (pcm.epoch == epoch.get() && (output.playbackHeadPosition.toLong() and 0xffffffffL) < writtenFrames && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(15)
                            android.util.Log.i("PetalAudio", "playback_complete underruns=${output.underrunCount}")
                        }
                        release()
                        if (pcm.epoch == epoch.get()) pcm.done()
                        continue
                    }
                    // Flow-matching speech arrives in bursts. Accumulate two seconds at
                    // startup so the next native phrase can be computed during playback.
                    val startupPrefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
                    val quickQwen = startupPrefs.getString("tts_engine", "kokoro") == "qwen" && startupPrefs.getBoolean("qwen_quick_start", false)
                    if (track == null && startupPrefs.getBoolean("tts_quality", false) && !quickQwen) {
                        val first = pcm
                        val chunks = mutableListOf(first.samples!!)
                        var frames = first.samples.size
                        var mergedChars = first.chars
                        val expressive = context.getSharedPreferences("assistant", Context.MODE_PRIVATE).getString("tts_engine", "zipvoice") in listOf("chatterbox", "qwen")
                        val deadline = android.os.SystemClock.elapsedRealtime() + if (expressive) 20000 else 4000
                        while (!closed && first.epoch == epoch.get() && (frames < first.rate * 2 || (expressive && chunks.size < 2)) && android.os.SystemClock.elapsedRealtime() < deadline) {
                            val next = pcmQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                            if (next.epoch != first.epoch) continue
                            if (next.samples == null || next.rate != first.rate) { deferred = next; break }
                            chunks.add(next.samples); frames += next.samples.size; mergedChars += next.chars
                        }
                        if (first.epoch != epoch.get()) continue
                        val merged = FloatArray(frames)
                        var offset = 0
                        for (chunk in chunks) { chunk.copyInto(merged, offset); offset += chunk.size }
                        pcm = first.copy(samples = merged, chars = mergedChars)
                    }
                    val samples = levelling.apply(pcm.samples!!, context.getSharedPreferences("assistant", Context.MODE_PRIVATE).getFloat("voice_level", 1f))
                    if (pcm.chars > 0) { spokenChars += pcm.chars; onSpoken(spokenChars) }
                    try {
                        if (track == null) {
                            check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is busy. Your reply is available as text." }
                            val output = AudioTrack.Builder().setAudioAttributes(attributes)
                                .setAudioFormat(AudioFormat.Builder().setSampleRate(pcm.rate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(pcm.rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT), pcm.rate * 4 / 2))
                                .setTransferMode(AudioTrack.MODE_STREAM).build()
                            track = output; activeEpoch = pcm.epoch; sampleRate = pcm.rate
                            // Pre-fill a short buffer before play() to avoid a startup underrun.
                            val prefill = minOf(samples.size, pcm.rate / 8)
                            val first = output.write(samples, 0, prefill, AudioTrack.WRITE_NON_BLOCKING).coerceAtLeast(0)
                            val voicePrefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
                            val bright = voicePrefs.getString("tts_engine", "kokoro") == "zipvoice" && voicePrefs.getBoolean("voice_bright", true)
                            output.playbackParams = PlaybackParams()
                                .setSpeed(voicePrefs.getFloat("voice_speed", 1f) * if (bright) 1.03f else 1f)
                                .setPitch(if (bright) 1.04f else 1f)
                            writtenFrames = first.toLong(); output.play(); state(true)
                            var offset = first
                            while (offset < samples.size && pcm.epoch == epoch.get()) {
                                val n = output.write(samples, offset, minOf(2048, samples.size - offset), AudioTrack.WRITE_BLOCKING)
                                check(n > 0) { "Audio output stopped" }; offset += n; writtenFrames += n
                            }
                        } else {
                            android.util.Log.i("PetalAudio", "pcm_boundary underruns=${track!!.underrunCount} queued_pcm=${pcmQueue.size}")
                            check(sampleRate == pcm.rate) { "Voice sample rate changed during playback" }
                            var offset = 0
                            while (offset < samples.size && pcm.epoch == epoch.get()) {
                                val n = track!!.write(samples, offset, minOf(2048, samples.size - offset), AudioTrack.WRITE_BLOCKING)
                                check(n > 0) { "Audio output stopped" }; offset += n; writtenFrames += n
                            }
                        }
                    } catch (e: Exception) { if (pcm.epoch == epoch.get()) error(e.message ?: "Speech playback failed"); release() }
                }
            } catch (_: InterruptedException) { /* shutdown */ }
            finally { release() }
        }
    }
    fun begin(): Long { cancel(); return epoch.get() }
    fun prepare(token: Long, done: () -> Unit = {}): Boolean = token == epoch.get() && textQueue.offer(Part(token, null, done, prepare = true))
    fun enqueue(token: Long, text: String, done: () -> Unit): Boolean = token == epoch.get() && textQueue.offer(Part(token, text, done))
    fun finish(token: Long, done: () -> Unit) {
        if (token == epoch.get() && !textQueue.offer(Part(token, null, done))) { cancel(); done() }
    }
    fun cancel() {
        epoch.incrementAndGet(); textQueue.clear(); pcmQueue.clear()
        track?.let { runCatching { it.pause(); it.flush() } }
        val engine = tts
        if (!closed) stopTask = stopper.submit { synchronized(lifecycle) { if (tts === engine) runCatching { engine?.stop() } } }
        state(false)
    }
    fun releaseIdle() { textQueue.offer(Part(epoch.get(), null, {}, true)) }
    fun close() { cancel(); closed = true; synthesis.shutdownNow(); playback.shutdownNow(); stopper.shutdown() }
}
