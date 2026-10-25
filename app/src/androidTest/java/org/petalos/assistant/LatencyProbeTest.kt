package org.petalos.assistant

import android.content.*
import android.os.IBinder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Matched input for portable/optimised runtime comparison, independent of editable prompt files. */
@RunWith(AndroidJUnit4::class)
class LatencyProbeTest {
    private class Callback : IInferenceCallback.Stub() {
        val done = CountDownLatch(1)
        val start = SystemClock.elapsedRealtime()
        var first = -1L
        var failure: String? = null
        var text = ""
        override fun onChunk(id: Long, data: ByteArray) { if (first < 0) first = SystemClock.elapsedRealtime() - start; text += data.toString(Charsets.UTF_8) }
        override fun onComplete(id: Long, elapsed: Long) { done.countDown() }
        override fun onError(id: Long, error: String) { failure = error; done.countDown() }
        fun await() { assertTrue(done.await(90, TimeUnit.SECONDS)); assertNull(failure, failure) }
    }
    @Test fun matchedShortPrompt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val threads = InstrumentationRegistry.getArguments().getString("threads", "4").toInt()
        val connected = CountDownLatch(1); var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); connected.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(connected.await(10, TimeUnit.SECONDS)); val service = remote!!
            Callback().also {
                if (InstrumentationRegistry.getArguments().getString("backend") == "hexagon") service.loadAccelerated("model.gguf", 4096, threads, it)
                else service.load("model.gguf", 4096, threads, it)
                it.await()
            }
            val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "You are the local petalOS assistant. Answer briefly in plain English."))
                .put(JSONObject().put("role", "user").put("content", "What is two plus two? Answer with the number only.")).toString()
            repeat(3) { index ->
                val reply = Callback(); service.chat(index.toLong() + 1, messages, 24, reply); reply.await()
                assertTrue(reply.text.contains("4"))
                android.util.Log.i("PetalLatency", "run=$index threads=$threads ttft_ms=${reply.first} total_ms=${SystemClock.elapsedRealtime() - reply.start}")
            }
        } finally { remote?.unload(); context.unbindService(connection) }
    }
}
