package es.jvbabi.overmail.server.data.search

/** How well a word answers a term, and how much such a hit is worth. */
internal enum class HitQuality(val weight: Double) {
    Whole(1.0), Beginning(0.85), Inside(0.6), Typo(0.3)
}

/** One word somebody typed. */
internal class SearchTerm(val typed: String, val folded: String) {
    /** From four letters on a part of a word will do; "ag" is in every second one. */
    val matchesInside: Boolean = folded.length >= 4

    val allowedTypos: Int = allowedTypos(folded)

    /** Whether a correction may go on behind what was typed, see [isCloseTo]. */
    val isOpen: Boolean = folded.length >= MIN_OPEN_LENGTH

    /** What [word] is to this term, or null; [typos] says whether one that is merely close counts. */
    fun qualityOf(word: String, typos: Boolean): HitQuality? {
        val at = word.indexOf(folded)
        return when {
            at == 0 -> if (word.length == folded.length) HitQuality.Whole else HitQuality.Beginning
            at > 0 && matchesInside -> HitQuality.Inside
            typos && word.isCloseTo(folded, allowedTypos) -> HitQuality.Typo
            else -> null
        }
    }
}

/** A text with the stretches that were searched for. */
data class Highlighted(val text: String, val matches: List<IntRange>)

/** What somebody typed, as the terms it is made of. */
class SearchQuery(typed: String) {
    internal val terms: List<SearchTerm> = typed.presentable().let { text ->
        text.searchWords()
            .filter { it.folded.length <= MAX_WORD_LENGTH }
            .map { SearchTerm(text.substring(it.start, it.end), it.folded) }
            .distinctBy { it.folded }
            .take(MAX_TERMS)
            .toList()
    }

    /** Whether there is nothing to search for. */
    val isEmpty: Boolean get() = terms.isEmpty()

    /** Marks the terms in [text]. The [corrected] ones are marked where a word is merely close to them. */
    fun highlight(text: String, corrected: Set<String>): Highlighted {
        val shown = text.presentable()
        return Highlighted(shown, hits(shown, corrected).map { it.range }.merged())
    }

    /**
     * The stretch of a [body] that says most about why the mail was found: the one with the most
     * different terms in it, and the better hits among equals. The beginning when there is none.
     */
    fun excerpt(body: String, corrected: Set<String>): Highlighted {
        val hits = hits(body, corrected)
        val best = hits.indices.maxByOrNull { first ->
            val bestPerTerm = HashMap<SearchTerm, Double>()
            for (index in first until hits.size) {
                val hit = hits[index]
                if (hit.range.last - hits[first].range.first >= EXCERPT_LENGTH - EXCERPT_LEAD) break
                bestPerTerm.merge(hit.term, hit.quality.weight, ::maxOf)
            }
            // maxBy keeps the first of equals, which is the earliest one in the mail.
            bestPerTerm.values.sum()
        }

        // A little of what stands before the first hit, from the beginning of a word on.
        var start = best?.let { (hits[it].range.first - EXCERPT_LEAD).coerceAtLeast(0) } ?: 0
        if (start > 0) {
            val space = body.indexOf(' ', start)
            if (best != null && space in 0 until hits[best].range.first) start = space + 1
        }
        var end = (start + EXCERPT_LENGTH).coerceAtMost(body.length)
        if (end < body.length) {
            val space = body.lastIndexOf(' ', end)
            if (space > start + EXCERPT_LENGTH / 2) end = space
        }

        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < body.length) "…" else ""
        return Highlighted(
            text = prefix + body.substring(start, end) + suffix,
            matches = hits
                .filter { it.range.first >= start && it.range.last < end }
                .map { it.range.first - start + prefix.length..it.range.last - start + prefix.length }
                .merged(),
        )
    }

    private class Hit(val term: SearchTerm, val quality: HitQuality, val range: IntRange)

    private fun hits(text: String, corrected: Set<String>): List<Hit> {
        val hits = mutableListOf<Hit>()
        for (word in text.searchWords()) {
            if (word.folded.length > MAX_WORD_LENGTH) continue
            for (term in terms) {
                val quality = term.qualityOf(word.folded, typos = term.typed in corrected) ?: continue
                val range = if (quality == HitQuality.Typo) word.start until word.end
                else word.folded.indexOf(term.folded).let { at -> word.range(at, at + term.folded.length) }
                hits.add(Hit(term, quality, range))
            }
        }
        return hits
    }

    private companion object {
        /** Each one is a condition of its own in the database. */
        const val MAX_TERMS = 10

        const val EXCERPT_LENGTH = 180
        const val EXCERPT_LEAD = 40
    }
}

/** Merges overlapping or adjacent ranges, so two terms that hit the same spot mark it once. */
private fun List<IntRange>.merged(): List<IntRange> {
    val result = mutableListOf<IntRange>()
    for (range in sortedBy { it.first }) {
        val last = result.lastOrNull()
        if (last != null && range.first <= last.last + 1) {
            if (range.last > last.last) result[result.lastIndex] = last.first..range.last
        } else {
            result.add(range)
        }
    }
    return result
}
