package org.petalos.assistant

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class OverlayWorkflowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation
    private val packageName = instrumentation.targetContext.packageName
    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun nodes(): List<AccessibilityNodeInfo> {
        fun walk(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
            if (node == null) return emptyList()
            return listOf(node) + (0 until node.childCount).flatMap { walk(node.getChild(it)) }
        }
        return automation.windows.flatMap { window ->
            val root = window.root
            if (root?.packageName?.toString() == packageName) walk(root) else emptyList()
        }
    }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        assertTrue("Overlay condition timed out", condition())
    }
    @Test fun summonedPanelListensStopsDismissesAndReopens() {
        assumeTrue(shell("settings get secure voice_interaction_service").contains(packageName))
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("assistant", android.content.Context.MODE_PRIVATE)
        val prior = prefs.getBoolean("assistant_overlay", true)
        prefs.edit().putBoolean("assistant_overlay", true).commit()
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        try {
            shell("cmd voiceinteraction show")
            await { nodes().any { it.text?.toString()?.startsWith("Listening ·") == true } }
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            await { audio.activeRecordingConfigurations.any { it.clientAudioSessionId > 0 } }
            if (android.os.Build.VERSION.SDK_INT >= 29) assertFalse("Android is silencing the assistant microphone",
                audio.activeRecordingConfigurations.filter { it.clientAudioSessionId > 0 }.any { it.isClientSilenced })
            assertTrue(nodes().any { it.text?.toString() == "Open Petal" })
            assertFalse("Summon launched full activity", shell("dumpsys activity activities").lineSequence().filter { it.contains("topResumedActivity=") }.any { it.contains("AssistantActivity") })
            val stop = nodes().first { it.text?.toString() == "Stop" && it.isEnabled }
            assertTrue(stop.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await { nodes().any { it.text?.toString() == "Ready when you are" } }
            shell("cmd voiceinteraction hide")
            await { nodes().none { it.text?.toString() == "Open Petal" } }
            shell("cmd voiceinteraction show")
            await { nodes().any { it.text?.toString()?.startsWith("Listening ·") == true } }
            shell("input keyevent KEYCODE_BACK")
            await { nodes().none { it.text?.toString() == "Open Petal" } }
        } finally {
            shell("cmd voiceinteraction hide")
            prefs.edit().putBoolean("assistant_overlay", prior).commit()
        }
    }
}
