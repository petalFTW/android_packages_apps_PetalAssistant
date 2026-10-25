package org.petalos.assistant

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAppTest {
    @Test fun fuzzyNamesResolveToRealApps() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        val tools = DeviceTools(context)
        for (spoken in listOf("insta gram", "whats app", "you tube", "sett ings")) {
            val outcome = runCatching { tools.execute(DeviceTool.OpenApp(spoken)) }.getOrNull()
            android.util.Log.i("PetalApps", "spoken=$spoken -> ${(outcome as? ToolOutcome.Review)?.action?.title ?: outcome}")
        }
        // "sett ings" must resolve to the Settings app on any device.
        val settings = tools.execute(DeviceTool.OpenApp("sett ings")) as? ToolOutcome.Review ?: error("Settings did not resolve")
        assertTrue("bad label: ${settings.action.title}", settings.action.title.contains("Setting", true) || settings.action.title.contains("sett", true))
        val launch = settings.action.action as? ReviewAction.Launch ?: error("not a launch action")
        assertTrue("launch intent lacks NEW_TASK (breaks overlay launch)", launch.intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        // Verify the system can actually resolve it (would otherwise fail on Continue).
        assertTrue("no activity resolves the app intent", launch.intent.resolveActivity(context.packageManager) != null)
        // Closing uses the same fuzzy resolver and must not crash.
        val closed = tools.execute(DeviceTool.CloseApp("sett ings")) as? ToolOutcome.Result ?: error("close did not return a result")
        android.util.Log.i("PetalApps", "close: ${closed.text}")
        assertTrue("unexpected close text: ${closed.text}", closed.text.contains("Closed", true) || closed.text.contains("stay open", true))
    }
}
