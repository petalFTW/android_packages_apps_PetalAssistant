package org.petalos.assistant

/** Whole-word, case-sensitive spoken substitutions; display text stays intact. */
class SpeechPronunciation(source: String) {
    private val words = source.lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        .mapNotNull { line ->
            val parts = line.split('=', limit = 2).map { it.trim() }
            if (parts.size == 2 && parts.all { it.isNotEmpty() }) parts[0] to parts[1] else null
        }.toMap()
    private val pattern = if (words.isEmpty()) null else Regex(
        "(?<![\\p{L}\\p{N}_])(?:" + words.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![\\p{L}\\p{N}_])")

    fun prepare(text: String): String = pattern?.replace(text) { words.getValue(it.value) } ?: text
}
