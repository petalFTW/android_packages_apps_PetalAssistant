package org.petalos.assistant

/**
 * Fuzzy app-name matching so spoken names that are not exactly right (case, spacing, "what's app",
 * "you tube", "insta") still resolve to the right app. Pure functions, unit-tested on the host.
 */
object AppNames {
    /** Common spoken/typed shorthands and misspellings mapped to the canonical normalised label. */
    val aliases: Map<String, String> = mapOf(
        "wa" to "whatsapp", "whatsapp" to "whatsapp", "whatsappmessenger" to "whatsapp", "whatsup" to "whatsapp", "watsapp" to "whatsapp",
        "yt" to "youtube", "youtube" to "youtube",
        "insta" to "instagram", "ig" to "instagram", "instagram" to "instagram", "instgram" to "instagram",
        "fb" to "facebook", "facebook" to "facebook", "faceb" to "facebook",
        "messenger" to "messenger", "fbmessenger" to "messenger",
        "snap" to "snapchat", "snapchat" to "snapchat",
        "telegram" to "telegram", "tg" to "telegram",
        "signal" to "signal", "tiktok" to "tiktok", "ticktock" to "tiktok",
        "gmail" to "gmail", "googlemail" to "gmail", "mail" to "gmail",
        "chrome" to "chrome", "googlechrome" to "chrome",
        "maps" to "maps", "googlemaps" to "maps", "gmaps" to "maps",
        "spotify" to "spotify", "netflix" to "netflix", "twitter" to "twitter", "x" to "twitter",
        "reddit" to "reddit", "discord" to "discord", "amazon" to "amazon", "paypal" to "paypal",
        "photos" to "photos", "googlephotos" to "photos", "gallery" to "photos",
        "dialer" to "phone", "phone" to "phone", "contacts" to "contacts", "messages" to "messages",
        "sms" to "messages", "settings" to "settings", "files" to "files", "clock" to "clock",
        "alarms" to "clock", "calendar" to "calendar", "calculator" to "calculator", "calc" to "calculator",
        "camera" to "camera", "music" to "music", "playstore" to "playstore", "store" to "playstore"
    )

    fun normalize(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }

    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val swap = prev; prev = cur; cur = swap
        }
        return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
    }

    /** 1.0 = certain, 0.0 = no match. */
    fun score(inputRaw: String, labelRaw: String, packageName: String): Double {
        val input = normalize(inputRaw)
        val label = normalize(labelRaw)
        if (input.isEmpty() || label.isEmpty()) return 0.0
        if (input == label) return 1.0
        val aliasInput = aliases[input]
        val aliasLabel = aliases[label]
        if (aliasInput == label || aliasLabel == input) return 0.97
        if (input.length >= 3 && (label.startsWith(input) || input.startsWith(label))) return 0.9
        if (input.length >= 4 && (label.contains(input) || input.contains(label))) return 0.8
        val segment = normalize(packageName.substringAfterLast('.'))
        if (input == segment) return 0.85
        if (input.length >= 4 && segment.contains(input)) return 0.55
        val sim = similarity(input, label)
        return if (sim >= 0.72) sim * 0.85 else 0.0
    }
}
