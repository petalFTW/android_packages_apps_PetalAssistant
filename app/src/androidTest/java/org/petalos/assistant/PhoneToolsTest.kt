package org.petalos.assistant

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneToolsTest {
    @Test fun phoneToolsReturnSaneOutcomes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Phone permissions not granted; skipping", PhonePermissions.ALL.all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED })
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        val tools = DeviceTools(context)
        val component = android.content.ComponentName(context, PetalNotificationService::class.java)
        runCatching { android.service.notification.NotificationListenerService.requestRebind(component) }
        val deadline = android.os.SystemClock.elapsedRealtime() + 8000
        while (PetalNotificationService.instance == null && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(200)
        android.util.Log.i("PetalTools", "listener_connected=${PetalNotificationService.instance != null}")
        for (tool in listOf(DeviceTool.Notifications, DeviceTool.ReadSms, DeviceTool.ReadCallLog, DeviceTool.LookupContact("a"), DeviceTool.DismissNotifications("Nonexistent"))) {
            val result = tools.execute(tool) as? ToolOutcome.Result ?: error("$tool should return a result")
            assertTrue("$tool returned blank", result.text.isNotBlank())
            android.util.Log.i("PetalTools", "${tool.javaClass.simpleName}: ${result.text.take(160)}")
        }
        val call = tools.execute(DeviceTool.Call("+447700900123")) as? ToolOutcome.Review ?: error("call should need review")
        assertTrue("call should review a Call action", call.action.action is ReviewAction.Call)
        val sms = tools.execute(DeviceTool.SendSms("+447700900123", "Test message; nothing is sent without confirmation.")) as? ToolOutcome.Review ?: error("sms should need review")
        assertTrue("sms should review a SendSms action", sms.action.action is ReviewAction.SendSms)
        // "Text X" must fall back to a new SMS when no matching notification is available.
        val message = tools.execute(DeviceTool.SendMessage("Mum", "Test message; nothing is sent without confirmation.")) as? ToolOutcome.Review
            ?: error("send_message should still produce a review via the SMS fallback")
        assertTrue("send_message should review a send action", message.action.action is ReviewAction.SendSms || message.action.action is ReviewAction.ReplyMessage)
        val directions = tools.execute(DeviceTool.Directions("Leeds station")) as? ToolOutcome.Review ?: error("directions should need review")
        val dirLaunch = directions.action.action as? ReviewAction.Launch ?: error("directions should review a launch action")
        assertTrue("directions intent lacks NEW_TASK", dirLaunch.intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
