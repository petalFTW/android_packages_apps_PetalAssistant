package org.petalos.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechPronunciationTest {
    @Test fun expandsNamesAndAcronymsWithoutChangingOtherWordsOrPunctuation() {
        val p = SpeechPronunciation("# comments\nSyn = sin\nGPU = G P U\nUI = U I\nWi-Fi = why fy\ninvalid")
        assertEquals("sin! The G P U uses Wi-Fiish, why fy and U I.", p.prepare("Syn! The GPU uses Wi-Fiish, Wi-Fi and UI."))
        assertEquals("Syntax, GPU2, gpu and GUIDE.", p.prepare("Syntax, GPU2, gpu and GUIDE."))
    }
    @Test fun replacementIsLiteralAndDoesNotCascade() {
        val p = SpeechPronunciation("Syn = GPU\nGPU = G P U\nprice = $5")
        assertEquals("GPU G P U $5?", p.prepare("Syn GPU price?"))
    }
}
