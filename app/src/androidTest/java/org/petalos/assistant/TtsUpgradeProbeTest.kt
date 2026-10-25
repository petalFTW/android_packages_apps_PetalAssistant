package org.petalos.assistant

import androidx.test.platform.app.InstrumentationRegistry
import ai.moonshine.voice.TextToSpeech
import ai.moonshine.voice.TranscriberOption
import org.junit.Test
import java.io.File

class TtsUpgradeProbeTest {
    @Test fun benchmarkSupertonic() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.petalos.assistant.voice.SupertonicTtsEngine(context).use { engine ->
            val loaded = android.os.SystemClock.elapsedRealtime()
            engine.load()
            android.util.Log.i("PetalTtsProbe", "supertonic_verified_load_ms=${android.os.SystemClock.elapsedRealtime()-loaded}")
            val metrics = org.json.JSONArray()
            for ((index, text) in listOf("Really? Of course! Let's give it a go.", "I've checked your notification permission. It's enabled, and you're ready to go.").withIndex()) {
                val start = android.os.SystemClock.elapsedRealtime()
                engine.synthesize(text) { pcm, rate ->
                    check(rate == 44100 && pcm.size > rate && pcm.all { it.isFinite() } && pcm.any { kotlin.math.abs(it) > .01f })
                    val ms = android.os.SystemClock.elapsedRealtime()-start
                    metrics.put(org.json.JSONObject().put("phrase_ms", ms).put("audio_seconds", pcm.size.toDouble()/rate))
                    android.util.Log.i("PetalTtsProbe", "supertonic_phrase_ms=$ms audio_seconds=${pcm.size.toDouble()/rate}")
                    val data = java.nio.ByteBuffer.allocate(pcm.size*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    for (v in pcm) data.putShort((v.coerceIn(-1f,1f)*32767).toInt().toShort())
                    val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    header.put("RIFF".toByteArray()).putInt(36+data.capacity()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate*2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity())
                    File(context.filesDir, "supertonic-probe-$index.wav").outputStream().use { it.write(header.array()); it.write(data.array()) }
                }
            }
            File(context.filesDir, "supertonic-probe.json").writeText(metrics.toString())
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val started = java.util.concurrent.CountDownLatch(1)
                val running = executor.submit<Boolean> {
                    started.countDown()
                    try { engine.synthesize("Let's take this one step at a time. ".repeat(30)) { _, _ -> }; false }
                    catch (e: IllegalStateException) { check(e.message == "Cancelled"); true }
                }
                check(started.await(1, java.util.concurrent.TimeUnit.SECONDS)); Thread.sleep(100)
                val stopping = android.os.SystemClock.elapsedRealtime(); engine.stop()
                check(running.get(10, java.util.concurrent.TimeUnit.SECONDS))
                android.util.Log.i("PetalTtsProbe", "supertonic_cancel_ms=${android.os.SystemClock.elapsedRealtime()-stopping}")
                engine.synthesize("Ready when you are.") { pcm, _ -> check(pcm.isNotEmpty()) }
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun supertonicVoicePresets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (preset in listOf("F1", "M2")) {
            org.petalos.assistant.voice.SupertonicTtsEngine(context, preset).use { engine ->
                engine.load()
                var samples = 0
                engine.synthesize("Testing the $preset voice.") { pcm, rate ->
                    check(rate == 44100 && pcm.all { it.isFinite() } && pcm.any { kotlin.math.abs(it) > .01f })
                    samples = pcm.size
                }
                check(samples > 44100) { "Preset $preset produced too little audio" }
                android.util.Log.i("PetalTtsProbe", "supertonic_preset=$preset samples=$samples")
            }
        }
    }
    @Test fun compareQwenThreads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Alternate ascending/descending order and hold sampling seed constant.
        for (threads in listOf(4, 6, 8, 8, 6, 4)) {
            org.petalos.assistant.voice.QwenTtsEngine(context, threads, 42).use { engine ->
                engine.load()
                val started = android.os.SystemClock.elapsedRealtime()
                var count = 0
                engine.synthesize("Really? Of course! Let's give it a go.") { pcm, rate ->
                    check(rate == 24000 && pcm.all { it.isFinite() }); count += pcm.size
                }
                check(count > 24000)
                android.util.Log.i("PetalTtsProbe", "qwen_threads=$threads phrase_ms=${android.os.SystemClock.elapsedRealtime()-started} samples=$count")
            }
        }
    }
    @Test fun benchmarkQwenHighTier() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.petalos.assistant.voice.QwenTtsEngine(context).use { engine ->
            val loading = android.os.SystemClock.elapsedRealtime()
            engine.load()
            android.util.Log.i("PetalTtsProbe", "qwen_verified_load_ms=${android.os.SystemClock.elapsedRealtime() - loading}")
            val start = android.os.SystemClock.elapsedRealtime()
            var count = 0
            engine.synthesize("Really? Of course! Let's give it a go.") { pcm, rate ->
                check(pcm.all { it.isFinite() } && rate == 24000)
                check(pcm.any { kotlin.math.abs(it) > .01f })
                count += pcm.size
                android.util.Log.i("PetalTtsProbe", "qwen_phrase_ms=${android.os.SystemClock.elapsedRealtime() - start} audio_seconds=${pcm.size.toDouble() / rate}")
                val data = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (v in pcm) data.putShort((v.coerceIn(-1f, 1f) * 32767).toInt().toShort())
                val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate*2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity())
                File(context.filesDir, "qwen-high-tier-probe.wav").outputStream().use { it.write(header.array()); it.write(data.array()) }
            }
            check(count > 24000)
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val begun = java.util.concurrent.CountDownLatch(1)
                val running = executor.submit<Boolean> {
                    begun.countDown()
                    try { engine.synthesize("This is a longer request that should stop before it finishes generating all its speech.") { _, _ -> }; false }
                    catch (e: IllegalStateException) { check(e.message == "Cancelled"); true }
                }
                check(begun.await(1, java.util.concurrent.TimeUnit.SECONDS)); Thread.sleep(300)
                val stop = android.os.SystemClock.elapsedRealtime(); engine.stop()
                check(running.get(20, java.util.concurrent.TimeUnit.SECONDS))
                android.util.Log.i("PetalTtsProbe", "qwen_cancel_ms=${android.os.SystemClock.elapsedRealtime() - stop}")
                engine.synthesize("Ready when you are.") { pcm, _ -> check(pcm.isNotEmpty()) }
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun benchmarkZipVoice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "zipvoice")
        val startLoad = android.os.SystemClock.elapsedRealtime()
        val steps = InstrumentationRegistry.getArguments().getString("steps", "8")
        val engine = TextToSpeech(context).language("en_us").voice("zipvoice_english_female").modelsFrom(root)
            .options(listOf(TranscriberOption("tts_root", root.absolutePath), TranscriberOption("zipvoice_num_step", steps)))
        try {
            engine.load()
            android.util.Log.i("PetalTtsProbe", "zipvoice_load_ms=${android.os.SystemClock.elapsedRealtime() - startLoad}")
            for ((index, text) in listOf("Really? Yes, of course! Let's take it one step at a time.", "I've checked your notification permission. It's enabled, and you're ready to go.").withIndex()) {
                val start = android.os.SystemClock.elapsedRealtime()
                val samples = java.io.ByteArrayOutputStream()
                var rate = 24000
                var first = true
                engine.pushText(text); engine.flush(); engine.endInput()
                while (engine.isStreaming) {
                    val chunk = engine.nextChunk() ?: continue
                    if (first) { first = false; android.util.Log.i("PetalTtsProbe", "zipvoice_steps=$steps sample=$index ttfa_ms=${android.os.SystemClock.elapsedRealtime() - start}") }
                    rate = chunk.sampleRateHz
                    for (sample in chunk.samples) { val value = (sample.coerceIn(-1f, 1f) * 32767).toInt(); samples.write(value and 255); samples.write((value shr 8) and 255) }
                }
                val pcm = samples.toByteArray()
                check(pcm.isNotEmpty())
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                android.util.Log.i("PetalTtsProbe", "zipvoice_steps=$steps sample=$index elapsed_ms=$elapsed audio_seconds=${pcm.size / 2.0 / rate} rtf=${elapsed / 1000.0 / (pcm.size / 2.0 / rate)}")
                val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size)
                File(context.filesDir, "zipvoice-$steps-$index.wav").outputStream().use { it.write(header.array()); it.write(pcm) }
            }
        } finally { engine.close() }
    }

    @Test fun previewShowsProgressBeforeAudioAndCanBeStopped() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val application = instrumentation.targetContext.applicationContext as android.app.Application
        val store = androidx.lifecycle.ViewModelStore()
        lateinit var model: AssistantModel
        try {
            instrumentation.runOnMainSync {
                model = AssistantModel(application)
                store.put("preview", model)
                model.previewVoice()
                check(model.state.value.previewingVoice && model.state.value.busy) { "Preview did not show progress before audio" }
                check(model.state.value.status.startsWith("Preparing"))
                model.stop()
                check(!model.state.value.previewingVoice && !model.state.value.busy) { "Preview could not be stopped" }
            }
        } finally { instrumentation.runOnMainSync { store.clear() } }
    }
    @Test fun benchmarkChatterbox() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.petalos.assistant.voice.ChatterboxTtsEngine(context).use { engine ->
            val loading = android.os.SystemClock.elapsedRealtime()
            engine.load()
            android.util.Log.i("PetalTtsProbe", "chatterbox_verified_load_ms=${android.os.SystemClock.elapsedRealtime() - loading}")
            val start = android.os.SystemClock.elapsedRealtime()
            var total = 0L
            engine.synthesize("Really? Yes, of course! Let's take it one step at a time.") { pcm, rate ->
                check(pcm.all { it.isFinite() })
                total += pcm.size
                val firstPcm = android.os.SystemClock.elapsedRealtime() - start
                val stt = ai.moonshine.voice.Transcriber()
                try {
                    stt.loadFromFiles(File(context.filesDir, "moonshine-medium").path, ai.moonshine.voice.JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING)
                    val recognised = stt.transcribeWithoutStreaming(pcm, rate).text()
                    check(recognised.contains("course", true) && recognised.contains("step", true)) { "Expressive speech did not retain fixture words" }
                } finally { stt.close() }
                android.util.Log.i("PetalTtsProbe", "chatterbox_ttfa_ms=$firstPcm audio_seconds=${pcm.size.toDouble() / rate}")
                val data = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (value in pcm) data.putShort((value.coerceIn(-1f, 1f) * 32767).toInt().toShort())
                val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity())
                File(context.filesDir, "chatterbox-prosody.wav").outputStream().use { it.write(header.array()); it.write(data.array()) }
            }
            check(total > 24000)
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val running = java.util.concurrent.CountDownLatch(1)
                val future = executor.submit<Boolean> {
                    running.countDown()
                    try { engine.synthesize("This longer sentence should be interrupted before the speech finishes generating.") { _, _ -> }; false }
                    catch (_: IllegalStateException) { true }
                }
                check(running.await(1, java.util.concurrent.TimeUnit.SECONDS))
                Thread.sleep(300)
                val cancelStart = android.os.SystemClock.elapsedRealtime()
                engine.stop()
                check(future.get(10, java.util.concurrent.TimeUnit.SECONDS)) { "Cancellation was ignored" }
                android.util.Log.i("PetalTtsProbe", "chatterbox_cancel_ms=${android.os.SystemClock.elapsedRealtime() - cancelStart}")
                engine.synthesize("Ready when you are.") { pcm, _ -> check(pcm.isNotEmpty()) }
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun adapterPreservesProsodyAndProducesAudio() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.petalos.assistant.voice.ZipVoiceTtsEngine(context).use { engine ->
            engine.load()
            var samples = 0L
            var pauses = 0
            engine.synthesize("Really? Yes, of course! Let's take it one step at a time.") { pcm, rate ->
                check(rate == 24000)
                check(pcm.all { it.isFinite() })
                samples += pcm.size
                if (pcm.isNotEmpty() && pcm.all { it == 0f }) pauses++
            }
            check(samples > 24000) { "Missing speech" }
            check(pauses == 3) { "Expected three preserved sentence pauses, got $pauses" }
            android.util.Log.i("PetalTtsProbe", "prosody_adapter samples=$samples preserved_pauses=$pauses")
        }
    }
    @Test fun qualityPlaybackAndCancellation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("assistant", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("tts_quality", false)
        val previousEngine = prefs.getString("tts_engine", null)
        val previousQuickStart = prefs.getBoolean("qwen_quick_start", false)
        val quickStart = InstrumentationRegistry.getArguments().getString("quickStart") == "true"
        val selectedEngine = InstrumentationRegistry.getArguments().getString("engine", "zipvoice")
        val failures = java.util.concurrent.CopyOnWriteArrayList<String>()
        val done = java.util.concurrent.CountDownLatch(1)
        var speechStarted = 0L
        val player = org.petalos.assistant.voice.SpeechPlayer(context, { playing -> if (playing) android.util.Log.i("PetalTtsProbe", "engine=$selectedEngine playback_start_ms=${android.os.SystemClock.elapsedRealtime() - speechStarted}") }, { failures.add(it); done.countDown() })
        var passed = false
        prefs.edit().putBoolean("tts_quality", true).putString("tts_engine", selectedEngine).putBoolean("qwen_quick_start", quickStart).commit()
        try {
            val token = player.begin()
            if (selectedEngine == "qwen") {
                val prepared = java.util.concurrent.CountDownLatch(1)
                check(player.prepare(token) { prepared.countDown() })
                check(prepared.await(20, java.util.concurrent.TimeUnit.SECONDS))
            }
            speechStarted = android.os.SystemClock.elapsedRealtime()
            check(player.enqueue(token, if (selectedEngine == "qwen") "Really? Of course!" else "Really? Yes, of course! Let's try my new British voice.", {}))
            check(player.enqueue(token, if (selectedEngine == "qwen") "Let's give it a go." else "Your notification permission is enabled. You can switch between quality and faster speech in Settings.", {}))
            player.finish(token) { done.countDown() }
            check(done.await(45, java.util.concurrent.TimeUnit.SECONDS)) { "Playback did not finish" }
            check(failures.isEmpty()) { failures.joinToString() }
            val cancelled = player.begin()
            check(player.enqueue(cancelled, "This sentence will be cancelled before it finishes.", {}))
            Thread.sleep(200)
            player.cancel()
            check(!player.enqueue(cancelled, "Stale speech must not play.", {}))
            val recovered = java.util.concurrent.CountDownLatch(1)
            val next = player.begin()
            speechStarted = android.os.SystemClock.elapsedRealtime()
            check(player.enqueue(next, "Ready when you are.", {}))
            player.finish(next) { recovered.countDown() }
            check(recovered.await(30, java.util.concurrent.TimeUnit.SECONDS)) { "Speech did not recover after cancellation" }
            check(failures.isEmpty()) { failures.joinToString() }
            passed = true
        } finally {
            player.close()
            val activate = InstrumentationRegistry.getArguments().getString("activate") == "true"
            val edit = prefs.edit().putBoolean("qwen_quick_start", previousQuickStart).putBoolean("tts_quality", if (passed && activate) true else previous)
            if (passed && activate) edit.putString("tts_engine", selectedEngine)
            else if (previousEngine == null) edit.remove("tts_engine") else edit.putString("tts_engine", previousEngine)
            edit.commit()
        }
    }
    @Test fun exportSupportedVoicesAndManifests() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "tts-upgrade-voices.json").writeText(TextToSpeech.getTtsVoices("en_us", emptyList()))
        for (voice in listOf("zipvoice_american_female", "zipvoice_english_female", "zipvoice_english_male", "kokoro_bf_emma")) {
            try {
                val options = listOf(TranscriberOption("voice", voice))
                File(context.filesDir, "tts-upgrade-$voice.json").writeText(TextToSpeech.getTtsDependencies("en_us", options))
                File(context.filesDir, "g2p-upgrade-$voice.json").writeText(TextToSpeech.getG2pDependencies("en_us", options))
            } catch (e: Exception) { android.util.Log.i("PetalTtsProbe", "unsupported_voice=$voice reason=${e.message}") }
        }
    }
}
