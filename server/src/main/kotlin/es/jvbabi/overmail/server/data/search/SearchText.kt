package es.jvbabi.overmail.server.data.search

import es.jvbabi.overmail.server.util.HtmlToText
import java.text.Normalizer
import kotlin.math.min

/*
 * How text is read for the search: what the index holds and what a query is compared with go
 * through the same functions, or the two would not find each other.
 */

/** One word of a text: [folded] as it is compared, [start] until [end] (exclusive) as it stands there. */
internal class TextWord(val folded: String, val start: Int, val end: Int, private val origins: IntArray) {
    /** The stretch of the text that the folded characters [from] until [until] came from. */
    fun range(from: Int, until: Int): IntRange = origins[from]..origins[until - 1]
}

/**
 * The words of the receiver: runs of letters and digits, in lowercase, umlauts spelled out and
 * accents dropped.
 *
 * Expects composed characters, see [presentable] -- an accent that is a character of its own
 * would end the word.
 */
internal fun String.searchWords(): Sequence<TextWord> = sequence {
    var index = 0
    while (index < length) {
        if (!this@searchWords[index].isLetterOrDigit()) {
            index++
            continue
        }
        val start = index
        while (index < length && this@searchWords[index].isLetterOrDigit()) index++

        val folded = StringBuilder(index - start)
        val origins = ArrayList<Int>(index - start)
        for (position in start until index) {
            for (char in this@searchWords[position].folded()) {
                folded.append(char)
                origins.add(position)
            }
        }
        yield(TextWord(folded.toString(), start, index, origins.toIntArray()))
    }
}

/**
 * The form the index stores: the words with one space around each, the ends included. That is what
 * lets a plain `LIKE` ask for a whole word (`% word %`), the beginning of one (`% word%`) and a
 * part of one (`%word%`).
 */
internal fun foldForIndex(texts: Iterable<String?>): String = buildString {
    append(' ')
    for (text in texts) {
        for (word in text.orEmpty().presentable().searchWords()) {
            // Longer than any word somebody types: an id, a hash, an encoded blob.
            if (word.folded.length > MAX_WORD_LENGTH) continue
            append(word.folded).append(' ')
        }
    }
}

/** Composed characters, and without the invisible ones senders pad a preheader with. */
internal fun String.presentable(): String =
    Normalizer.normalize(this, Normalizer.Form.NFC).replace(INVISIBLE, "")

/**
 * The body of a mail as running text on one line, for the index and for an excerpt alike.
 *
 * The plain text part where it says something. Next to html it often does not -- "your client
 * cannot show this mail" -- so a short one only counts when the html has even less. Of a url only
 * the host stays: the rest is tracking ids, and a hit in there is one nobody can see.
 */
internal fun readableBody(text: String?, html: String?): String {
    // Some senders put their markup into the plain text part.
    val plain = text.orEmpty().trim().let { if (MARKUP in it) HtmlToText.convert(it, linkTargets = false) else it }
    val body = if (html.isNullOrBlank() || plain.length >= TELLING_LENGTH) plain
    else HtmlToText.convert(html, linkTargets = false).let { if (it.length > plain.length) it else plain }

    return body
        .take(MAX_BODY_LENGTH)
        .replace(URL) { it.groupValues[1] }
        .presentable()
        .replace(RULE, " ")
        .replace(WHITESPACE, " ")
        .trim()
}

private fun Char.folded(): String = when (val lower = lowercaseChar()) {
    in 'a'..'z', in '0'..'9' -> lower.toString()
    'ä' -> "ae"
    'ö' -> "oe"
    'ü' -> "ue"
    'ß' -> "ss"
    else ->
        if (lower.code < 128) lower.toString()
        else Normalizer.normalize(lower.toString(), Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() }
            .ifEmpty { lower.toString() }
}

/** What a typo may cost a word of this length, see [isCloseTo]. */
internal fun allowedTypos(token: String): Int = when {
    // A number that is off by one is another number: 2025 is not a typo of 2026.
    token.length < 4 || token.any { it.isDigit() } -> 0
    token.length < 8 -> 1
    else -> 2
}

/**
 * Whether the receiver is [token] give or take [allowed] typos -- a letter missing, one too many,
 * a wrong one or two swapped. From [MIN_OPEN_LENGTH] letters on the receiver may go on behind it;
 * below that, nearly every longer word begins close to the token.
 */
internal fun String.isCloseTo(token: String, allowed: Int): Boolean {
    if (allowed == 0 || length < token.length - allowed) return false
    val open = token.length >= MIN_OPEN_LENGTH
    if (!open && length > token.length + allowed) return false
    val compared = min(length, token.length + allowed)

    // Optimal string alignment distance between the token and every beginning of the word at
    // once: the last row holds the distance to each of them.
    var beforePrevious = IntArray(compared + 1)
    var previous = IntArray(compared + 1) { it }
    var current = IntArray(compared + 1)
    for (i in 1..token.length) {
        current[0] = i
        var rowMinimum = i
        for (j in 1..compared) {
            val cost = if (token[i - 1] == this[j - 1]) 0 else 1
            var distance = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            if (i > 1 && j > 1 && token[i - 1] == this[j - 2] && token[i - 2] == this[j - 1]) {
                distance = min(distance, beforePrevious[j - 2] + 1)
            }
            current[j] = distance
            rowMinimum = min(rowMinimum, distance)
        }
        // Every beginning is already further off than allowed, and it only gets worse.
        if (rowMinimum > allowed) return false
        val recycled = beforePrevious
        beforePrevious = previous
        previous = current
        current = recycled
    }

    if (!open) return previous[compared] <= allowed
    return (token.length - allowed..compared).any { previous[it] <= allowed }
}

internal const val MAX_WORD_LENGTH = 40
internal const val MIN_OPEN_LENGTH = 6
private const val TELLING_LENGTH = 200

/** A few mails carry a whole log file; what follows after this much text is not what they are found by. */
private const val MAX_BODY_LENGTH = 200_000

private val MARKUP = Regex("</(?:p|td|div|a)>", RegexOption.IGNORE_CASE)
private val URL = Regex("""https?://([^\s/<>()\[\]"?#]+)[^\s<>()\[\]"]*""", RegexOption.IGNORE_CASE)

/** What draws a line in a plain text mail: `-----`, `* * * *`. */
private val RULE = Regex("""([^\p{L}\p{N}\s])(?:\s?\1){3,}""")
private val WHITESPACE = Regex("""[\s\p{Z}]+""")
private val INVISIBLE = Regex("""[\p{Cf}\u034F\u115F\u1160\u17B4\u17B5\u3164]+""")
