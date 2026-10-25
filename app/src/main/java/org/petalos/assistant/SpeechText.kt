package org.petalos.assistant

/** Keep punctuation for the acoustic model; remove only display formatting. */
object SpeechText {
    fun prepare(text: String): String = text
        .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("(?m)^\\s*#{1,6}\\s+"), "")
        .replace(Regex("[*`_]"), "")
        .replace("…", "...")
        .trim()

    // The native ZipVoice port trims trailing silence from every sentence.
    // Restore modest sentence/clause spacing instead of joining words together.
    fun pauseMs(text: String): Int {
        val end = text.trimEnd().trimEnd('"', '\'', '”', '’', ')', ']')
        return when {
            end.endsWith("...") -> 320
            end.endsWith("?") -> 240
            end.endsWith("!") -> 180
            end.endsWith(".") -> 180
            end.endsWith(";") || end.endsWith(":") -> 120
            end.endsWith(",") || end.endsWith("—") -> 80
            else -> 0
        }
    }
}
