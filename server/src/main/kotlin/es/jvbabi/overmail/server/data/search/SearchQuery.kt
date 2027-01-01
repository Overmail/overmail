package es.jvbabi.overmail.server.data.search

/** How well a word answers a term, and how much such a hit is worth. */
internal enum class HitQuality(val weight: Double) {
    Whole(1.0), Beginning(0.85), Inside(0.6), Typo(0.3)
}

/** Where a term typed behind a prefix has to be: `von:anna`, `an:anna`, `tag:uni`. */
internal enum class SearchScope { Sender, Recipients, Label }

/** One word somebody typed; without a [scope] it may be anywhere in the mail. */
internal class SearchTerm(val typed: String, val folded: String, val scope: SearchScope? = null) {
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

/**
 * What somebody typed, as the terms it is made of. With [prefixes], a word behind `von:` or `from:`
 * has to be in the sender, one behind `an:` or `to:` in the recipients and one behind `tag:` or
 * `label:` in the name of a label; without, they are words like any other.
 */
class SearchQuery(typed: String, prefixes: Boolean = true) {
    private val all: List<SearchTerm> = typed.presentable().let { text ->
        val scoped = if (prefixes) PREFIX.findAll(text).toList() else emptyList()
        text.searchWords()
            .filter { it.folded.length <= MAX_WORD_LENGTH }
            .mapNotNull { word ->
                val prefix = scoped.firstOrNull { word.start in it.range }
                // The prefix itself says where to look, not what for.
                if (prefix != null && word.start < prefix.groups[2]!!.range.first) return@mapNotNull null
                val scope = when (prefix?.groupValues?.get(1)?.lowercase()) {
                    null -> null
                    "von", "from" -> SearchScope.Sender
                    "an", "to" -> SearchScope.Recipients
                    else -> SearchScope.Label
                }
                SearchTerm(text.substring(word.start, word.end), word.folded, scope)
            }
            .distinctBy { it.folded to it.scope }
            .take(MAX_TERMS)
            .toList()
    }

    /** What the text of a mail is searched for. */
    internal val terms: List<SearchTerm> = all.filter { it.scope != SearchScope.Label }

    /** What is asked of the labels, which are not in the index: they come and go without the mail changing. */
    internal val labelTerms: List<SearchTerm> = all.filter { it.scope == SearchScope.Label }

    /** Whether there is no text to search for. */
    val isEmpty: Boolean get() = terms.isEmpty()

    /**
     * Marks the terms in [text]. The [corrected] ones are marked where a word is merely close to
     * them, and those that are only meant for the sender where the text [isSender].
     */
    fun highlight(text: String, corrected: Set<String>, isSender: Boolean = false): Highlighted {
        val shown = text.presentable()
        return Highlighted(shown, hits(shown, corrected, isSender).map { it.range }.merged())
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

    private fun hits(text: String, corrected: Set<String>, isSender: Boolean = false): List<Hit> {
        val wanted = terms.filter { it.scope == null || (isSender && it.scope == SearchScope.Sender) }
        val hits = mutableListOf<Hit>()
        for (word in text.searchWords()) {
            if (word.folded.length > MAX_WORD_LENGTH) continue
            for (term in wanted) {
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

        /** The word behind it may be a space away, and may not have been typed yet. */
        val PREFIX = Regex("""(?<![\p{L}\p{N}])(von|from|an|to|tags?|labels?):\s*(\S*)""", RegexOption.IGNORE_CASE)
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
