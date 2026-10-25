package org.petalos.assistant

import org.junit.Assert.*
import org.junit.Test
class SpeechChunksTest {
    @Test fun waitsForUsefulTextButFlushesFinalFragment() {
        assertNull(SpeechChunks.next("An unfinished clause", false))
        assertEquals(20, SpeechChunks.next("An unfinished clause", true))
        assertEquals(7, SpeechChunks.next("Hello. Next sentence", false))
    }
    @Test fun longSentencesStayWithinTwelveWords() {
        val text = (1..100).joinToString(" ") { "hi" } + "."
        val length = SpeechChunks.next(text, false)!!
        assertEquals(12, text.take(length).trim().split(" ").size)
        assertTrue(length < 180)
    }
    @Test fun qualityVoiceKeepsLongerPhrasesAndSentenceBoundaries() {
        val text = (1..100).joinToString(" ") { "word" }
        val length = SpeechChunks.next(text, false, 24, 320)!!
        assertEquals(24, text.take(length).trim().split(" ").size)
        assertEquals(7, SpeechChunks.next("Hello. Next sentence", false, 24, 320))
    }
    @Test fun preservesQuestionsQuotesAndAbbreviations() {
        assertNull(SpeechChunks.next("Really?", false))
        assertNull(SpeechChunks.next("Really?", false, 24, 320))
        assertEquals(9, SpeechChunks.next("Really?! Next", false, 24, 320))
        assertEquals(18, SpeechChunks.next("Dr. Jones agreed. Next", false, 24, 320))
        assertEquals(9, SpeechChunks.next("\"Hello.\" Next", false, 24, 320))
        assertEquals(240, SpeechText.pauseMs("Really?\""))
        assertEquals(320, SpeechText.pauseMs("Well…".replace("…", "...")))
        assertEquals("Really? Yes, of course!", SpeechText.prepare("**Really?** Yes, _of course_!"))
    }
    @Test fun doesNotCutSurrogatePairs() {
        val text = "a".repeat(179) + "🌷" + "a".repeat(100)
        assertEquals(179, SpeechChunks.next(text, false))
    }
}
