package org.petalos.assistant

import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchTest {
    @Test fun webSearchReturnsAResultOrAClearMessage() {
        for (query in listOf("Eiffel Tower height", "capital of France", "GTA 5 Steam price")) {
            val result = WebSearch.search(query)
            assertTrue("blank result for $query", result.isNotBlank())
            android.util.Log.i("PetalWeb", "query=$query result=${result.take(240)}")
        }
        val reviews = WebSearch.search("Baldur's Gate 3 Steam reviews")
        android.util.Log.i("PetalWeb", "reviews=$reviews")
        assertTrue("no review summary: $reviews", reviews.contains("review", true) && reviews.contains("positive", true))
        // Proximity search uses coordinates (Leeds city centre here) and sorts by real distance.
        for (phrase in listOf("nearest Bella Italia", "where can I find a Bella Italia", "Bella Italia close by", "closest Bella Italia to me")) {
            val nearby = WebSearch.search(phrase, 53.8008, -1.5491)
            android.util.Log.i("PetalWeb", "nearby phrase=$phrase result=${nearby.take(120)}")
            assertTrue("no nearby results for '$phrase': $nearby", nearby.contains("Bella Italia", true) && nearby.contains("km", true))
        }
        for (query in listOf("Bella Italia Leeds reviews", "Premier Inn Manchester price", "Dishoom menu prices")) {
            val result = WebSearch.search(query)
            assertTrue("blank result for $query", result.isNotBlank())
            android.util.Log.i("PetalWeb", "general query=$query result=${result.take(240)}")
        }
    }
}
