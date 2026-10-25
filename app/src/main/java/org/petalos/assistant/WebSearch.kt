package org.petalos.assistant

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Explicit HTTPS lookup. Everything else in Petal is local; using this tool sends the query to
 * ordinary web servers (DuckDuckGo, Steam and Wikipedia) and nothing else.
 */
object WebSearch {
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS).build()

    private val reviewWords = Regex("\\b(reviews?|ratings?|stars?|worth|verdict|score)\\b", RegexOption.IGNORE_CASE)
    private val priceWords = Regex("\\b(prices?|cost|how much|menu|menus|fee|fees|deal|deals)\\b|[£$€]", RegexOption.IGNORE_CASE)
    private val infoWords = Regex("\\b(reviews?|ratings?|stars?|worth|price|prices?|cost|how much|menu|hotel|restaurant|cafe|pub|shop|store|open|opening|address|near|best)\\b", RegexOption.IGNORE_CASE)
    private val proximityWords = Regex("\\b(nearest|closest|close by|close to me|near ?me|near here|near my|nearby|around me|around here|local|where can i find|where can i get)\\b", RegexOption.IGNORE_CASE)

    private fun get(url: String): String? {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) PetalAssistant/1.0").build()
        return runCatching {
            client.newCall(request).execute().use { response -> if (response.isSuccessful) response.body?.string() else null }
        }.getOrNull()
    }

    private fun decodeEntities(input: String): String = input
        .replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")

    private fun stripTags(input: String): String = decodeEntities(Regex("<[^>]+>").replace(input, " ")).replace(Regex("\\s+"), " ").trim()

    fun search(query: String, latitude: Double? = null, longitude: Double? = null): String {
        val q = query.trim().take(300)
        if (q.isEmpty()) return "No search query was given."
        // Proximity questions use the phone's location via OpenStreetMap, sorted by real distance.
        if (latitude != null && longitude != null && proximityWords.containsMatchIn(q)) {
            nearbyPlace(q, latitude, longitude)?.let { return it }
        }
        val wantsReviews = reviewWords.containsMatchIn(q)
        val wantsPrice = priceWords.containsMatchIn(q)

        // Steam has precise, non-scraped price and review APIs.
        if (Regex("\\bsteam\\b", RegexOption.IGNORE_CASE).containsMatchIn(q)) {
            if (wantsReviews) steamReviews(q)?.let { return it }
            if (wantsPrice) steamPrice(q)?.let { return it }
        }

        val results = htmlResults(q)
        // For review/price/place questions, read the top pages for a rating or a price.
        if (wantsReviews || wantsPrice || infoWords.containsMatchIn(q)) {
            val insight = pageInsight(q, wantsReviews, wantsPrice)
            if (insight != null) return if (results != null) "$insight | $results" else insight
        }
        instantAnswer(q)?.let { return it }
        results?.let { return it }
        wikipedia(q)?.let { return it }
        return "No web results found for \"$q\"."
    }

    private fun placeName(query: String): String = query
        .replace(proximityWords, " ")
        .replace(Regex("(?i)\\b(where is|where's|where|find|show|the|a|an|is|are|to|for|me|my|in|at)\\b"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.asin(Math.sqrt(a))
    }

    /**
     * Approximate location from the public IP, used when the phone has no GPS/network fix.
     * City-level only; the request is made to ipapi.co / ipinfo.io and nothing else is sent.
     */
    fun approximateLocation(): Triple<Double, Double, String>? = ipInfo() ?: ipApi()

    private fun ipInfo(): Triple<Double, Double, String>? = runCatching {
        val json = org.json.JSONObject(get("https://ipinfo.io/json") ?: return@runCatching null)
        val parts = json.optString("loc").split(",")
        if (parts.size != 2) return@runCatching null
        val lat = parts[0].toDoubleOrNull() ?: return@runCatching null
        val lon = parts[1].toDoubleOrNull() ?: return@runCatching null
        Triple(lat, lon, json.optString("city").ifBlank { "your area" })
    }.getOrNull()

    private fun ipApi(): Triple<Double, Double, String>? = runCatching {
        val json = org.json.JSONObject(get("https://ipapi.co/json/") ?: return@runCatching null)
        val lat = json.optDouble("latitude", Double.NaN)
        val lon = json.optDouble("longitude", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return@runCatching null
        Triple(lat, lon, json.optString("city").ifBlank { "your area" })
    }.getOrNull()

    /** Nearest matching places by real distance from the phone, via OpenStreetMap Nominatim. */
    private fun nearbyPlace(query: String, latitude: Double, longitude: Double): String? = runCatching {
        val name = placeName(query)
        if (name.isBlank()) return@runCatching null
        val encoded = java.net.URLEncoder.encode(name, "UTF-8")
        val d = 0.6
        val viewbox = "${longitude - d},${latitude - d},${longitude + d},${latitude + d}"
        val bounded = "https://nominatim.openstreetmap.org/search?q=$encoded&format=jsonv2&addressdetails=1&limit=20&viewbox=$viewbox&bounded=1"
        val anywhere = "https://nominatim.openstreetmap.org/search?q=$encoded&format=jsonv2&addressdetails=1&limit=20"
        var array = org.json.JSONArray(get(bounded) ?: "[]")
        if (array.length() == 0) array = org.json.JSONArray(get(anywhere) ?: "[]")
        val places = (0 until array.length()).mapNotNull { i ->
            val item = array.getJSONObject(i)
            val plat = item.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
            val plon = item.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
            val display = item.optString("display_name").trim()
            val short = display.substringBefore(",").trim().ifBlank { name }
            Triple(short, display, haversineKm(latitude, longitude, plat, plon))
        }.sortedBy { it.third }
        if (places.isEmpty()) return@runCatching null
        val lines = places.take(3).joinToString("; ") { "${it.first} — ${it.second} (${"%.1f".format(it.third)} km away)" }
        "Nearest matches for \"$name\": $lines"
    }.getOrNull()

    private fun resolveUrl(href: String): String? {
        val decoded = decodeEntities(href)
        if (decoded.contains("duckduckgo.com/l/")) {
            val encoded = Regex("[?&]uddg=([^&]+)").find(decoded)?.groupValues?.get(1) ?: return null
            return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrNull()?.takeIf { it.startsWith("http") }
        }
        return decoded.takeIf { it.startsWith("http") }
    }

    private fun topUrls(query: String, limit: Int): List<String> = runCatching {
        val body = get("https://html.duckduckgo.com/html/?q=${java.net.URLEncoder.encode(query, "UTF-8")}") ?: return emptyList()
        Regex("<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(body).mapNotNull { resolveUrl(it.groupValues[1]) }.filter { !it.contains("duckduckgo.com") }.distinct().take(limit).toList()
    }.getOrDefault(emptyList())

    /** Best-effort rating and price read from the top result pages, for non-Steam sites. */
    private fun pageInsight(query: String, wantRating: Boolean, wantPrice: Boolean): String? {
        for (url in topUrls(query, 3)) {
            val host = runCatching { java.net.URI(url).host }.getOrNull() ?: continue
            val page = get(url) ?: continue
            val text = stripTags(Regex("<(script|style)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE).replace(page, " "))
            val rating = if (wantRating) extractRating(text) else null
            val price = if (wantPrice) extractPrice(text) else null
            if (rating != null || price != null) {
                val parts = listOfNotNull(rating?.let { "rated $it" }, price?.let { "price $it" })
                return "$host — ${parts.joinToString(", ")}"
            }
        }
        return null
    }

    private fun extractRating(text: String): String? {
        Regex("([0-5](?:\\.\\d)?)\\s*(?:/|out of)\\s*5\\b", RegexOption.IGNORE_CASE).find(text)?.let { return "${it.groupValues[1]}/5" }
        Regex("([0-5](?:\\.\\d)?)\\s*(?:stars?|★)", RegexOption.IGNORE_CASE).find(text)?.let { return "${it.groupValues[1]} stars" }
        Regex("([0-5](?:\\.\\d)?)\\s*\\(\\s*([\\d,]{2,})\\s*(?:reviews?|ratings?)\\)", RegexOption.IGNORE_CASE).find(text)?.let { return "${it.groupValues[1]}/5 (${it.groupValues[2]} reviews)" }
        Regex("([\\d,]{2,})\\s+reviews?\\b", RegexOption.IGNORE_CASE).find(text)?.let { return "${it.groupValues[1]} reviews" }
        return null
    }

    private fun extractPrice(text: String): String? =
        Regex("[£$€]\\s?\\d[\\d.,]{0,9}").findAll(text).map { it.value.trim() }.firstOrNull { it.length in 3..12 }

    private fun steamTerm(query: String): String = query
        .replace(Regex("(?i)\\b(how much is|how much|what's|whats|check|the|reviews?|ratings?|prices?|price of|price|cost of|cost|on steam|steam|for|of)\\b"), " ")
        .replace(Regex("\\s+"), " ").trim()

    private fun steamApp(query: String): org.json.JSONObject? = runCatching {
        val term = steamTerm(query); if (term.isEmpty()) return@runCatching null
        val json = org.json.JSONObject(get("https://store.steampowered.com/api/storesearch/?term=${java.net.URLEncoder.encode(term, "UTF-8")}&cc=gb&l=en") ?: return@runCatching null)
        val items = json.optJSONArray("items") ?: return@runCatching null
        (0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.optString("type") == "app" }
    }.getOrNull()

    private fun steamPrice(query: String): String? = runCatching {
        val item = steamApp(query) ?: return@runCatching null
        val price = item.optJSONObject("price") ?: return@runCatching null
        val finalMinor = price.optInt("final", -1)
        if (finalMinor < 0) return@runCatching null
        val symbol = when (price.optString("currency")) { "GBP" -> "£"; "USD" -> "$"; "EUR" -> "€"; else -> "" }
        "${item.optString("name")} on Steam: $symbol%.2f".format(finalMinor / 100.0)
    }.getOrNull()

    private fun steamReviews(query: String): String? = runCatching {
        val item = steamApp(query) ?: return@runCatching null
        val id = item.optInt("id", -1)
        if (id < 0) return@runCatching null
        val reviews = org.json.JSONObject(get("https://store.steampowered.com/appreviews/$id?json=1&language=all&purchase_type=all&num_per_page=0") ?: return@runCatching null)
        val summary = reviews.optJSONObject("query_summary") ?: return@runCatching null
        val desc = summary.optString("review_score_desc").trim()
        if (desc.isBlank()) return@runCatching null
        "Steam reviews for ${item.optString("name")}: $desc — ${summary.optInt("total_positive")} positive, ${summary.optInt("total_negative")} negative."
    }.getOrNull()

    private fun instantAnswer(query: String): String? = runCatching {
        val json = org.json.JSONObject(get("https://api.duckduckgo.com/?q=${java.net.URLEncoder.encode(query, "UTF-8")}&format=json&no_html=1&skip_disambig=1") ?: return@runCatching null)
        val text = listOf("Answer", "AbstractText", "Definition")
            .map { json.optString(it).trim() }.firstOrNull { it.isNotBlank() } ?: return@runCatching null
        val source = json.optString("AbstractSource").trim().ifBlank { "DuckDuckGo" }
        "Web result ($source): ${text.take(700)}"
    }.getOrNull()

    private fun htmlResults(query: String): String? = runCatching {
        val body = get("https://html.duckduckgo.com/html/?q=${java.net.URLEncoder.encode(query, "UTF-8")}") ?: return@runCatching null
        val options = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        val titles = Regex("<a[^>]*class=\"result__a\"[^>]*>(.*?)</a>", options).findAll(body).map { stripTags(it.groupValues[1]) }.toList()
        val snippets = Regex("<a[^>]*class=\"result__snippet\"[^>]*>(.*?)</a>", options).findAll(body).map { stripTags(it.groupValues[1]) }.toList()
        val lines = titles.indices.take(5).mapNotNull { i ->
            val title = titles.getOrNull(i)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val snippet = snippets.getOrNull(i)?.takeIf { it.isNotBlank() }
            if (snippet != null) "$title — ${snippet.take(240)}" else title
        }
        if (lines.isEmpty()) null else "Web results: ${lines.joinToString(" | ")}".take(1100)
    }.getOrNull()

    private fun wikipedia(query: String): String? = runCatching {
        val url = "https://en.wikipedia.org/w/rest.php/v1/search/page?q=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=3"
        val json = org.json.JSONObject(get(url) ?: return@runCatching null)
        val pages = json.optJSONArray("pages") ?: return@runCatching null
        val lines = buildList {
            for (i in 0 until pages.length()) {
                val page = pages.getJSONObject(i)
                val title = page.optString("title").trim()
                val excerpt = decodeEntities(Regex("<[^>]+>").replace(page.optString("excerpt").trim(), "")).trim()
                if (title.isNotBlank()) add("$title: ${excerpt.take(300)}")
            }
        }
        if (lines.isEmpty()) null else "Web results (Wikipedia): ${lines.joinToString(" | ")}".take(900)
    }.getOrNull()
}
