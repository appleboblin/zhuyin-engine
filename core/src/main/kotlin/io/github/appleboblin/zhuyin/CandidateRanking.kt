/*
 * Based on CandidateLearning.kt from Dynamic Zhuyin Keyboard v1.4.0
 * (commit f68e9e88a9f4cd27e21344e901505997ca58afde), © 2026 Rainbow Sky,
 * Apache License 2.0. Changed for zhuyin-engine: moved into the
 * io.github.appleboblin.zhuyin package and keeps only [CandidateRanking],
 * which has no Android dependencies; the settings and legacy migration
 * objects are left out.
 */

package io.github.appleboblin.zhuyin

internal object CandidateRanking {
    fun order(
        manualCandidates: List<String>,
        dictionaryCandidates: List<String>,
        learnedCounts: Map<String, Int>,
        learnedCandidates: List<String> = emptyList()
    ): List<String> {
        val manual = manualCandidates.distinct()
        val manualSet = manual.toSet()
        val dictionarySet = dictionaryCandidates.toSet()
        val learned = learnedCandidates
            .filter { it !in manualSet && it !in dictionarySet }
            .distinct()
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<String>> {
                    learnedCounts[it.value] ?: 0
                }.thenBy { it.index }
            )
            .map { it.value }
        val prioritizedSet = manualSet + learned
        val dictionary = dictionaryCandidates
            .filter { it !in prioritizedSet }
            .distinct()
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<String>> {
                    it.index.toLong() - (learnedCounts[it.value] ?: 0).toLong()
                }.thenBy { it.index }
            )
            .map { it.value }
        return manual + learned + dictionary
    }
}
