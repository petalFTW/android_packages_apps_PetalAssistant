package org.petalos.assistant

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import org.petalos.assistant.voice.MoonshineStt
import java.util.concurrent.Executors

/** Standard Android speech entry point; never starts a microphone until the caller requests it. */
class PetalRecognitionService : RecognitionService() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var callback: Callback? = null
    private var text = ""
    @Volatile private var epoch = 0L
    private var engine: MoonshineStt? = null
    private fun bundle(value: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(value)) }
    override fun onStartListening(intent: Intent, listener: Callback) {
        if (callback != null) { listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); return }
        callback = listener; text = ""; val id = ++epoch
        worker.execute {
            try {
                engine = MoonshineStt(this, { partial -> main.post { if (id == epoch) { text = partial; runCatching { listener.partialResults(bundle(partial)) } } } },
                    { final -> main.post { if (id == epoch) complete(final) } },
                    { main.post { if (id == epoch) { runCatching { listener.error(SpeechRecognizer.ERROR_AUDIO) }; cancel() } } }).also { it.load() }
                if (id == epoch) { listener.readyForSpeech(Bundle()); engine?.start() }
            } catch (_: Exception) { main.post { if (id == epoch) { runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }; cancel() } } }
        }
    }
    private fun complete(value: String) {
        val listener = callback ?: return
        if (value.isNotBlank()) runCatching { listener.endOfSpeech(); listener.results(bundle(value)) }
        else runCatching { listener.error(SpeechRecognizer.ERROR_NO_MATCH) }
        cancel()
    }
    private fun cancel() { epoch++; callback = null; worker.execute { runCatching { engine?.stop(); engine?.close() }; engine = null } }
    override fun onStopListening(listener: Callback) { complete(text) }
    override fun onCancel(listener: Callback) { cancel() }
    override fun onDestroy() { cancel(); worker.shutdown(); super.onDestroy() }
}
