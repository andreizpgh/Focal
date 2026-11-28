package app.focal.ui.note

import app.focal.core.TextWords
import app.focal.ui.state.ParagraphUi
import java.io.Serializable
import java.text.Normalizer

/** Offsets are valid only for this stored revision. Small enough to retain across recreation. */
internal data class ReviewSpan(val paragraphId: Long, val revision: Long, val start: Int, val end: Int) : Serializable {
    fun text(paragraph: ParagraphUi) = paragraph.text.substring(start, end)
}

internal fun ParagraphUi.reviewSpan(range: IntRange): ReviewSpan =
    ReviewSpan(id, revision, range.first, range.last + 1)

/** Consecutive doubtful words can be heard and replaced as one phrase. */
internal fun ParagraphUi.unclearSpans(): List<ReviewSpan> = buildList {
    var i = 0
    while (i < words.size) {
        if (!words[i].doubtful) { i++; continue }
        val first = i
        while (i + 1 < words.size && words[i + 1].doubtful &&
            !TextWords.endsSentence(text.substring(words[i].start, words[i].end))) i++
        val range = TextWords.lexicalRange(text, words[first].start, words[i++].end)
        if (range != null) add(reviewSpan(range))
    }
}

/**
 * Confident spellings of the same word already present anywhere in the note (bounded for huge imported texts).
 * Ranks 1-edit Damerau-Levenshtein matches ahead of stem-anchored 2-edit matches on long words, preferring
 * spellings repeated multiple times and occurrences closer to [span].
 */
internal fun nearbySpellings(paragraphs: List<ParagraphUi>, span: ReviewSpan): List<String> {
    val index = paragraphs.indexOfFirst { it.id == span.paragraphId }
    if (index < 0) return emptyList()
    val paragraph = paragraphs[index]
    val selected = span.text(paragraph)
    val key = spellingKey(selected)
    if (key.length !in 4..40 || !key.all(TextWords::isLetterOrMark)) return emptyList()
    val foldedTarget = foldEquivalents(key)

    data class Entry(var bestDist: Int, var count: Int, var minDistanceWords: Int, val surface: String)
    val candidates = linkedMapOf<String, Entry>()
    val hit = paragraph.words.binarySearchBy(span.start) { it.end }.let { if (it < 0) -it - 1 else it }
    var inspected = 0
    for (pIdx in paragraphs.indices) {
        val p = paragraphs[pIdx]
        for (wIdx in p.words.indices) {
            if (++inspected > MAX_INSPECTED_WORDS) break
            val word = p.words[wIdx]
            if (pIdx == index && word.end > span.start && word.start < span.end) continue
            if (word.doubtful || !word.confident || word.end - word.start > 44) continue
            val range = TextWords.lexicalRange(p.text, word.start, word.end) ?: continue
            val rawValue = p.text.substring(range)
            val otherKey = spellingKey(rawValue)
            if (otherKey == key || otherKey.length < 4 || !otherKey.all(TextWords::isLetterOrMark)) continue
            val d = candidateDistance(foldedTarget, foldEquivalents(otherKey)) ?: continue
            val wordGap = if (pIdx == index) kotlin.math.abs(wIdx - hit) else kotlin.math.abs(pIdx - index) * 64 + wIdx
            val sentenceInitial = wIdx == 0 || TextWords.endsSentence(
                p.text.substring(p.words[wIdx - 1].start, p.words[wIdx - 1].end),
            )
            val adapted = adaptCase(selected, rawValue, sentenceInitial)
            val existing = candidates[otherKey]
            if (existing == null) {
                candidates[otherKey] = Entry(d, 1, wordGap, adapted)
            } else {
                existing.count++
                if (d < existing.bestDist) existing.bestDist = d
                if (wordGap < existing.minDistanceWords) existing.minDistanceWords = wordGap
            }
        }
        if (inspected > MAX_INSPECTED_WORDS) break
    }
    return candidates.values
        .sortedWith(compareBy<Entry> { it.bestDist }.thenByDescending { it.count }.thenBy { it.minDistanceWords })
        .take(3)
        .map { it.surface }
}

private const val MAX_INSPECTED_WORDS = 4_000

internal fun spellingKey(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFC)

private fun foldEquivalents(normalizedLower: String): String {
    var changed = false
    for (c in normalizedLower) {
        if (c == 'ё' || c == 'ş' || c == 'ţ') { changed = true; break }
    }
    if (!changed) return normalizedLower
    val out = CharArray(normalizedLower.length)
    for (i in normalizedLower.indices) {
        out[i] = when (val c = normalizedLower[i]) {
            'ё' -> 'е'
            'ş' -> 'ș'
            'ţ' -> 'ț'
            else -> c
        }
    }
    return String(out)
}

private fun adaptCase(selected: String, candidate: String, candidateSentenceInitial: Boolean): String {
    if (selected.isEmpty() || candidate.isEmpty()) return candidate
    if (candidateSentenceInitial && selected[0].isLowerCase() && candidate[0].isUpperCase() &&
        candidate.drop(1).all { !it.isUpperCase() }
    ) {
        return candidate.lowercase()
    }
    if (selected[0].isUpperCase() && selected.drop(1).all { !it.isUpperCase() } && candidate[0].isLowerCase()) {
        return candidate.replaceFirstChar { it.titlecase() }
    }
    return candidate
}

/** Conflicting edits in this note give no reliable suggestion for another occurrence. */
internal fun previousWording(paragraphs: List<ParagraphUi>, selected: String): String? {
    if (selected.length > 80) return null
    val key = spellingKey(selected)
    var found: String? = null
    for (paragraph in paragraphs) for (wording in paragraph.reviewedWording) {
        if (spellingKey(wording.original) != key || spellingKey(wording.replacement) == key) continue
        if (found != null && found != wording.replacement) return null
        found = wording.replacement
    }
    return found
}

private fun candidateDistance(a: String, b: String): Int? {
    if (a == b) return null
    if (oneEditOrTransposeApart(a, b)) {
        if (a.length == 4 && b.length == 4 && a[0] != b[0] && a.last() != b.last()) return null
        return 1
    }
    if (a.length >= 8 && b.length >= 8 && kotlin.math.abs(a.length - b.length) <= 2 &&
        a.startsWith(b.substring(0, 4)) && a.last() == b.last() && damerauLevenshteinAtMost2(a, b) <= 2
    ) {
        return 2
    }
    return null
}

private fun oneEditOrTransposeApart(a: String, b: String): Boolean {
    if (a == b || kotlin.math.abs(a.length - b.length) > 1) return false
    val prefix = a.commonPrefixWith(b).length
    val suffix = a.commonSuffixWith(b).length
    if (prefix + suffix >= maxOf(a.length, b.length) - 1) return true
    // Single adjacent transposition ("Сентинел" vs "Сетнинел", "teh" vs "the").
    if (a.length == b.length && prefix + suffix >= a.length - 2 && prefix + 1 < a.length) {
        return a[prefix] == b[prefix + 1] && a[prefix + 1] == b[prefix]
    }
    return false
}

private fun damerauLevenshteinAtMost2(a: String, b: String): Int {
    val n = a.length
    val m = b.length
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in 0..n) dp[i][0] = i
    for (j in 0..m) dp[0][j] = j
    for (i in 1..n) {
        var rowMin = 3
        for (j in 1..m) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                v = minOf(v, dp[i - 2][j - 2] + 1)
            }
            dp[i][j] = v
            if (v < rowMin) rowMin = v
        }
        if (rowMin > 2) return 3
    }
    return dp[n][m]
}
