package com.farshekashan.keyfarsi

import org.json.JSONObject

/**
 * Fully local n-gram predictor. It ranks the user's own bigram/trigram counts;
 * no text or telemetry is sent over the network.
 */
internal object OfflinePredictionEngine {
    fun nextWords(previousWords: List<String>, bigrams: JSONObject, trigrams: JSONObject, limit: Int = 3): List<String> {
        if (previousWords.isEmpty() || limit <= 0) return emptyList()
        val previous = previousWords.last()
        val normalizedPrevious = PersianSpellChecker.normalize(previous)
        if (normalizedPrevious.isBlank()) return emptyList()

        val scores = linkedMapOf<String, Int>()
        // Two-word context has higher weight than one-word context.
        if (previousWords.size >= 2) {
            val first = PersianSpellChecker.normalize(previousWords[previousWords.lastIndex - 1])
            val key = "$first\u001f$normalizedPrevious"
            val trigram = trigrams.optJSONObject(key)
            if (trigram != null) {
                val keys = trigram.keys()
                while (keys.hasNext()) {
                    val word = keys.next()
                    val count = trigram.optInt(word, 0).coerceAtLeast(0)
                    if (word.isNotBlank() && count > 0) scores[word] = (scores[word] ?: 0) + count * 5
                }
            }
        }

        val bigram = bigrams.optJSONObject(normalizedPrevious)
            ?: bigrams.optJSONObject(previous)
        if (bigram != null) {
            val keys = bigram.keys()
            while (keys.hasNext()) {
                val word = keys.next()
                val count = bigram.optInt(word, 0).coerceAtLeast(0)
                if (word.isNotBlank() && count > 0) scores[word] = (scores[word] ?: 0) + count
            }
        }
        return scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key.length }
        ).take(limit).map { it.key }
    }
}
