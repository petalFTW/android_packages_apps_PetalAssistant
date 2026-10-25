package org.petalos.assistant

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

class InferenceService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = Semaphore(1)
    private val lifecycle = Any()
    private var handle = 0L
    private val cancelEpoch = java.util.concurrent.atomic.AtomicLong()
    private val binder = object : IInferenceService.Stub() {
        override fun load(filename: String, contextSize: Int, threads: Int, callback: IInferenceCallback) = loadInternal(filename, contextSize, threads, callback, false)
        override fun loadAccelerated(filename: String, contextSize: Int, threads: Int, callback: IInferenceCallback) = loadInternal(filename, contextSize, threads, callback, true)
        private fun loadInternal(filename: String, contextSize: Int, threads: Int, callback: IInferenceCallback, accelerated: Boolean) = submit(0, callback) {
            require(!accelerated || BuildConfig.HAS_HEXAGON) { "This APK contains the CPU runtime only" }
            require(contextSize == 4096 || contextSize == 8192)
            require(threads in 1..8)
            require(filename == "model.gguf")
            val model = File(filesDir, filename)
            val verifyStart = SystemClock.elapsedRealtime()
            val digest = MessageDigest.getInstance("SHA-256")
            model.inputStream().use { stream ->
                val buffer = ByteArray(1024 * 1024)
                while (true) { val n = stream.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            val expected = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"
            require(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "Model checksum mismatch" }
            val verifyMs = SystemClock.elapsedRealtime() - verifyStart
            val nativeStart = SystemClock.elapsedRealtime()
            synchronized(lifecycle) {
                if (handle != 0L) NativeLlm.destroy(handle)
                handle = 0
                if (accelerated) {
                    // DSP firmware is loaded from a real file by FastRPC. On ROM builds where
                    // the HTP library exists only inside the APK, offload fails even though the
                    // CPU runtime and the verified model are usable.
                    handle = try {
                        NativeLlm.create(model.path, contextSize, threads, true, applicationInfo.nativeLibraryDir)
                    } catch (e: IllegalStateException) {
                        android.util.Log.w("PetalBench", "NPU model load failed; retrying on CPU", e)
                        0L
                    }
                }
                if (handle == 0L) {
                    handle = NativeLlm.create(model.path, contextSize, threads, false, applicationInfo.nativeLibraryDir)
                }
                check(handle != 0L) { "Native model load failed" }
            }
            android.util.Log.i("PetalBench", "model_verify_ms=$verifyMs native_load_ms=${SystemClock.elapsedRealtime() - nativeStart} context=$contextSize threads=$threads")
        }
        override fun chat(requestId: Long, messagesJson: String, maxTokens: Int, callback: IInferenceCallback) {
            try { generateInternal(requestId, Prompts.chatTemplate(messagesJson), maxTokens, callback, true) }
            catch (e: Exception) { runCatching { callback.onError(requestId, e.message ?: "Invalid conversation") } }
        }
        override fun chatWithTools(requestId: Long, messagesJson: String, maxTokens: Int, callback: IInferenceCallback) {
            try {
                val grammar = assets.open("prompts/tools.gbnf").bufferedReader().use { it.readText() }
                generateInternal(requestId, Prompts.chatTemplate(messagesJson), maxTokens, callback, true, grammar)
            } catch (e: Exception) { runCatching { callback.onError(requestId, e.message ?: "Invalid device request") } }
        }
        override fun chatWithGrammar(requestId: Long, messagesJson: String, grammar: String, maxTokens: Int, callback: IInferenceCallback) {
            try {
                val resolved = grammar.ifBlank { assets.open("prompts/tools.gbnf").bufferedReader().use { it.readText() } }
                generateInternal(requestId, Prompts.chatTemplate(messagesJson), maxTokens, callback, true, resolved)
            } catch (e: Exception) { runCatching { callback.onError(requestId, e.message ?: "Invalid device request") } }
        }
        override fun generate(requestId: Long, text: String, maxTokens: Int, callback: IInferenceCallback) = generateInternal(requestId, text, maxTokens, callback, false)
        private fun generateInternal(requestId: Long, text: String, maxTokens: Int, callback: IInferenceCallback, chat: Boolean, grammar: String = "") {
            val epoch = cancelEpoch.get()
            submit(requestId, callback) {
            require(text.length in 1..16384 && maxTokens in 1..512)
            val engine = synchronized(lifecycle) {
                check(epoch == cancelEpoch.get()) { "Cancelled" }
                if (handle != 0L) NativeLlm.resetCancellation(handle)
                handle
            }
            check(engine != 0L) { "Load a verified model first" }
            NativeLlm.generate(engine, text.toByteArray(Charsets.UTF_8), maxTokens, object : NativeLlm.Sink {
                override fun onChunk(bytes: ByteArray) { callback.onChunk(requestId, bytes) }
            }, chat, grammar)
        }
        }
        override fun cancel() { cancelEpoch.incrementAndGet(); synchronized(lifecycle) { if (handle != 0L) NativeLlm.cancel(handle) } }
        override fun unload() {
            cancel()
            worker.execute { synchronized(lifecycle) { if (handle != 0L) NativeLlm.destroy(handle); handle = 0 } }
        }
        override fun unloadIfIdle() = releaseIdleModel()
    }
    private fun submit(id: Long, cb: IInferenceCallback, block: () -> Unit) {
        if (!pending.tryAcquire()) { cb.onError(id, "Inference busy"); return }
        worker.execute {
            val start = SystemClock.elapsedRealtime()
            var error: String? = null
            try { block() }
            catch (e: Exception) { error = e.message ?: "Inference failed" }
            finally { pending.release() }
            runCatching {
                if (error != null) cb.onError(id, error)
                else cb.onComplete(id, SystemClock.elapsedRealtime() - start)
            }
        }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // UI-hidden callbacks are not memory emergencies. Never invalidate an
        // active request: close an idle model while holding the request permit.
        if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) releaseIdleModel()
    }
    private fun releaseIdleModel() {
        if (pending.tryAcquire()) {
            worker.execute {
                try { synchronized(lifecycle) { if (handle != 0L) NativeLlm.destroy(handle); handle = 0 } }
                finally { pending.release() }
            }
        }
    }
    override fun onBind(intent: Intent): IBinder = binder
    override fun onDestroy() { binder.unload(); worker.shutdown(); super.onDestroy() }
}
