package org.petalos.assistant

import android.app.Activity
import android.content.*
import android.os.*
import android.util.Log
import android.widget.*
import java.io.ByteArrayOutputStream
import org.petalos.assistant.voice.*
import java.util.concurrent.Executors

class BenchmarkActivity : Activity() {
    private val voiceWorker = Executors.newSingleThreadExecutor()
    private var stt: MoonshineStt? = null
    private var engine: IInferenceService? = null
    private lateinit var status: TextView
    private val output = ByteArrayOutputStream()
    private var start = 0L
    private var first = false
    private val callback = object : IInferenceCallback.Stub() {
        override fun onChunk(requestId: Long, utf8: ByteArray) {
            if (!first) { first = true; Log.i("PetalBench", "ttft_ms=${SystemClock.elapsedRealtime() - start}") }
            output.write(utf8)
            val text = output.toString("UTF-8")
            runOnUiThread { status.text = text }
        }
        override fun onComplete(requestId: Long, elapsedMs: Long) {
            Log.i("PetalBench", "request=$requestId elapsed_ms=$elapsedMs")
            if (requestId == 0L && intent.getStringExtra("benchmark") == "qwen") runOnUiThread {
                output.reset(); first = false; start = SystemClock.elapsedRealtime()
                engine?.generate(start, "Explain what a local assistant does in one sentence.", 128, this)
            }
            runOnUiThread { status.append("\nCompleted in $elapsedMs ms") }
        }
        override fun onError(requestId: Long, message: String) {
            Log.e("PetalBench", "request=$requestId error=$message")
            runOnUiThread { status.text = message }
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { engine = IInferenceService.Stub.asInterface(binder); status.text = "Service connected. Stage model.gguf, then load."; if (intent.getStringExtra("benchmark") == "qwen") engine?.load("model.gguf", intent.getIntExtra("context", 4096), 4, callback) }
        override fun onServiceDisconnected(name: ComponentName) { engine = null }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        NativeLlm.redirectDiagnostics(java.io.File(filesDir, "native-diagnostics.log").absolutePath)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val prompt = EditText(this).apply { setText("Explain what a local assistant does in one sentence.") }
        status = TextView(this)
        fun button(label: String, action: () -> Unit) { layout.addView(Button(this).apply { text = label; setOnClickListener { action() } }) }
        layout.addView(prompt)
        button("Load Qwen (4K, 4 threads)") { engine?.load("model.gguf", 4096, 4, callback) }
        button("Generate") { output.reset(); first = false; start = SystemClock.elapsedRealtime(); engine?.generate(start, prompt.text.toString(), 128, callback) }
        button("Cancel") { engine?.cancel() }
        button("Unload") { engine?.unload() }
        button("Benchmark Kokoro (downloads assets on first use)") { voiceWorker.execute { runCatching { benchmarkKokoro(this) }.onFailure { Log.e("PetalBench", "tts_error", it) } } }
        button("Start Tiny STT (downloads assets on first use)") {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
            } else voiceWorker.execute {
                runCatching {
                    stt?.close()
                    stt = MoonshineStt(this, { runOnUiThread { status.text = it } }, { Log.i("PetalBench", "stt_final_ms=${SystemClock.elapsedRealtime()}"); runOnUiThread { status.text = it } })
                    stt!!.load(); stt!!.start()
                }.onFailure { Log.e("PetalBench", "stt_setup_error", it) }
            }
        }
        button("Stop STT") { voiceWorker.execute { stt?.stop() } }
        layout.addView(status)
        if (intent.getStringExtra("benchmark") != null) {
            layout.removeView(status)
            setContentView(status)
        } else setContentView(layout)
        bindService(Intent(this, InferenceService::class.java), connection, BIND_AUTO_CREATE)
        if (intent.getStringExtra("benchmark") == "stt") voiceWorker.execute {
            runCatching {
                stt = MoonshineStt(this, {}, {})
                val loadStart = SystemClock.elapsedRealtime()
                stt!!.load()
                Log.i("PetalBench", "stt_setup_load_ms=${SystemClock.elapsedRealtime() - loadStart} ready=true")
            }.onFailure { Log.e("PetalBench", "stt_setup_error", it) }
        }
        if (intent.getStringExtra("benchmark") == "kokoro") voiceWorker.execute { runCatching { benchmarkKokoro(this) }.onFailure { Log.e("PetalBench", "tts_error", it) } }
    }
    override fun onDestroy() { engine?.cancel(); voiceWorker.execute { stt?.close() }; voiceWorker.shutdown(); unbindService(connection); super.onDestroy() }
}
