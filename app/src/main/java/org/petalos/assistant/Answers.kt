package org.petalos.assistant

/** Small, testable post-checks that keep answers on point regardless of model drift. */
object Answers {
    private val valueQuestion = Regex("\\b(price|cost|how much|worth|how many|how old)\\b", RegexOption.IGNORE_CASE)
    private val money = Regex("[£$€]\\s?\\d[\\d.,]*")

    /**
     * If the user asked for a price and the tool findings contain one but the model left it out,
     * put the value in front. Guarantees value questions are answered on point.
     */
    /**
     * Cut an immediate repeated block (the small model sometimes loops). Keeps the first copy and
     * drops the repeat, e.g. "…a b c d e f a b c d e f" -> "…a b c d e f".
     */
    fun trimRepetition(text: String): String {
        val words = text.trim().split(Regex("\\s+"))
        if (words.size < 12) return text
        val maxRun = minOf(24, words.size / 2)
        for (len in maxRun downTo 6) {
            val suffix = words.subList(words.size - len, words.size)
            val earlier = (0..(words.size - len - 1)).firstOrNull { start -> words.subList(start, start + len) == suffix }
            if (earlier != null) {
                val cut = words.subList(0, earlier + len).joinToString(" ").trim()
                if (cut.isNotEmpty()) return cut
            }
        }
        return text
    }

    /** Reveal text up to [chars], extended to the next word boundary so words are not cut. */
    fun revealUpTo(text: String, chars: Int): String {
        if (chars <= 0 || chars >= text.length) return text
        var end = chars.coerceAtMost(text.length)
        if (end < text.length && !text[end].isWhitespace()) {
            val next = (end until text.length).firstOrNull { text[it].isWhitespace() } ?: text.length
            end = next
        }
        return text.substring(0, end)
    }

    fun ensureRequestedValue(request: String, findings: String, text: String): String {
        if (!valueQuestion.containsMatchIn(request)) return text
        val price = money.find(findings)?.value?.trim() ?: return text
        val digits = price.filter { it.isDigit() }
        return if (text.contains(price) || (digits.isNotEmpty() && text.contains(digits))) text else "It's $price. $text"
    }
}
