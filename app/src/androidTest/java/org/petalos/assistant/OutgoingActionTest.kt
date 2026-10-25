package org.petalos.assistant

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A "text X" request must reach a review card (no message is actually sent). */
class OutgoingActionTest {
    private fun awaitIdle(model: AssistantModel, timeoutMs: Long = 180000) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (model.state.value.busy && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
        Thread.sleep(500)
    }
    @Test fun textRequestReachesAReviewCard() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Chat pack required", ModelPacks(context).present("chat"))
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        org.junit.Assume.assumeTrue("Phone permissions required", PhonePermissions.ALL.all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED })
        val app = context.applicationContext as Application
        app.getSharedPreferences("assistant", Context.MODE_PRIVATE).edit().putBoolean("speak", false).commit()
        val model = AssistantModel(app)
        try {
            Thread.sleep(6000)
            model.send("Text Mum saying I'll be home soon.")
            awaitIdle(model)
            val review = model.state.value.review
            android.util.Log.i("PetalOutgoing", "review=${review?.title} error=${model.state.value.error}")
            assertNotNull("no review card for a text request: ${model.state.value.error}", review)
            val action = review!!.action
            assertTrue("unexpected action: $action", action is ReviewAction.SendSms || action is ReviewAction.ReplyMessage)
            assertTrue("review did not name the recipient: ${review.title}", review.title.contains("Mum", true))
            model.reviewed(false) // cancel; nothing is sent
            model.send("Call Mum.")
            awaitIdle(model)
            val call = model.state.value.review
            android.util.Log.i("PetalOutgoing", "call_review=${call?.title} error=${model.state.value.error}")
            assertNotNull("no review card for a call request: ${model.state.value.error}", call)
            assertTrue("unexpected call action: ${call!!.action}", call.action is ReviewAction.Call)
            assertTrue("call review did not name the recipient: ${call.title}", call.title.contains("Mum", true))
            model.reviewed(false) // cancel; no call is placed
        } finally { model.stop() }
    }
}
