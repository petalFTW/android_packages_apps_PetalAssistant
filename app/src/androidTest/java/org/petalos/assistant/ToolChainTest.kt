package org.petalos.assistant

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drives the real AssistantModel to confirm a request can chain more than one device tool. */
class ToolChainTest {
    @Test fun chainsMultipleToolsInOneRequest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as Application
        org.junit.Assume.assumeTrue("Chat pack required", ModelPacks(context).present("chat"))
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        app.getSharedPreferences("assistant", Context.MODE_PRIVATE).edit().putBoolean("speak", false).commit()
        val model = AssistantModel(app)
        try {
            Thread.sleep(6000)
            val before = model.state.value.messages.size
            model.send("First read my SMS inbox, then read my notifications, then summarise both.")
            assertTrue("request was rejected: ${model.state.value.error}", model.state.value.error == null)
            val deadline = SystemClock.elapsedRealtime() + 180000
            while (model.state.value.busy && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
            val turn = model.state.value.messages.drop(before)
            val tools = turn.filter { it.role == "tool" }
            val roles = turn.map { it.role }
            android.util.Log.i("PetalChain", "roles=$roles tools=${tools.size}")
            tools.forEach { android.util.Log.i("PetalChain", "result=${it.text.take(90)}") }
            assertTrue("expected at least one tool call", tools.isNotEmpty())
            assertTrue("expected a multi-step chain", tools.map { it.text.take(40) }.distinct().size >= 2)
            val final = turn.lastOrNull()
            assertTrue("expected a final assistant answer", final != null && final.role == "assistant" && final.text.isNotBlank())
        } finally { model.stop() }
    }
}
