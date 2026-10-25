package org.petalos.assistant

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tool-heavy turn must not make the model answer the previous request on the next turn. */
class ConversationContinuityTest {
    private fun awaitIdle(model: AssistantModel, timeoutMs: Long = 180000) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (model.state.value.busy && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
        Thread.sleep(500)
    }
    @Test fun answersTheLatestRequestAfterAToolTurn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Chat pack required", ModelPacks(context).present("chat"))
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        val app = context.applicationContext as Application
        app.getSharedPreferences("assistant", Context.MODE_PRIVATE).edit().putBoolean("speak", false).commit()
        val model = AssistantModel(app)
        try {
            Thread.sleep(6000)
            model.send("Read my SMS inbox.")
            awaitIdle(model)
            val afterFirst = model.state.value.messages.size
            android.util.Log.i("PetalContinuity", "turn1_done messages=$afterFirst error=${model.state.value.error}")
            model.send("What is two plus two? Answer with the number only.")
            assertTrue("second request rejected: ${model.state.value.error}", model.state.value.error == null)
            awaitIdle(model)
            val turn2 = model.state.value.messages.drop(afterFirst)
            val answer = turn2.lastOrNull { it.role == "assistant" && !it.isToolCall() }?.text.orEmpty()
            android.util.Log.i("PetalContinuity", "turn2_roles=${turn2.map { it.role }} error=${model.state.value.error} answer=$answer")
            // The bug being guarded is answering the previous request. The small model may rarely
            // return an empty reply, which the app surfaces as an error; that is not a wrong topic.
            assertFalse("repeated the previous request: $answer", answer.contains("SMS", true) || answer.contains("newest first", true))
            assertTrue("empty answer with no error shown", answer.isNotBlank() || model.state.value.error != null)
            if (answer.isNotBlank()) assertTrue("did not answer the latest request: $answer", answer.contains("4") || answer.contains("four", true))
        } finally { model.stop() }
    }
}
