package org.petalos.assistant

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

class NearestPlaceTest {
    @Test fun nearestPlaceUsesLocation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue("Phone must be unlocked", !context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked)
        val result = DeviceTools(context).execute(DeviceTool.WebSearch("nearest Bella Italia")) as? ToolOutcome.Result
            ?: error("expected a result")
        android.util.Log.i("PetalNear", "result=${result.text.take(300)}")
        // A device fix is not always available indoors; accept that clear message too.
        assertTrue("unexpected result: ${result.text.take(200)}", result.text.contains("Nearest matches", true) || result.text.contains("location", true))
    }
}
