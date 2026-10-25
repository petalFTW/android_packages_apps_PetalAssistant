package org.petalos.assistant

object SpeechChunks {
    /** Keep sentence punctuation intact and bound long clauses without cutting words. */
    fun next(text: String, complete: Boolean, maxWords: Int = 12, maxChars: Int = 180): Int? {
        if (text.isEmpty()) return null
        val ending = if (complete) "(?:\\s+|$)" else "\\s+"
        val punctuation = Regex("[.!?]+[\\\"'”’)]*$ending").findAll(text).firstOrNull { match ->
            val prefix = text.substring(0, match.range.first)
            val word = prefix.takeLastWhile { !it.isWhitespace() }.lowercase()
            // Titles and common dotted abbreviations do not end a sentence.
            word !in setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "e.g", "i.e")
        }?.range?.last?.plus(1)
        val words = Regex("\\S+\\s+").findAll(text).take(maxWords).toList()
        val wordLimit = if (words.size == maxWords) words.last().range.last + 1 else null
        val charLimit = if (text.length >= maxChars) {
            val space = text.lastIndexOf(' ', maxChars - 1)
            if (space >= maxChars / 2) space + 1 else maxChars
        } else null
        var size = listOfNotNull(punctuation, wordLimit, charLimit, if (complete) text.length else null).minOrNull() ?: return null
        // At a forced quality limit prefer an existing clause boundary.
        if (maxWords > 12 && size < text.length && size != punctuation) {
            val clause = Regex("[,;:—]\\s+").findAll(text.take(size)).lastOrNull()?.range?.last?.plus(1)
            if (clause != null && clause >= size / 2) size = clause
        }
        if (size < text.length && text[size - 1].isHighSurrogate()) size--
        return size.takeIf { it > 0 }
    }
}
