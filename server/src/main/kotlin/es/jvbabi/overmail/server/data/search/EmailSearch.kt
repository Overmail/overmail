package es.jvbabi.overmail.server.data.search

import es.jvbabi.overmail.server.database.models.Email
import es.jvbabi.overmail.server.database.models.EmailLabels
import es.jvbabi.overmail.server.database.models.EmailRecipients
import es.jvbabi.overmail.server.database.models.EmailSearchEntries
import es.jvbabi.overmail.server.database.models.EmailSearchWords
import es.jvbabi.overmail.server.database.models.EmailUser
import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.ImapAccounts
import es.jvbabi.overmail.server.database.models.User
import es.jvbabi.overmail.server.database.models.emailIsNotSpam
import org.jetbrains.exposed.v1.core.Case
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.charLength
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.intLiteral
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.math.exp
import kotlin.time.Clock
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A mail a search found. */
data class EmailMatch(
    val id: Email.Id,
    /** The words it was found without, as they were typed. */
    val missing: List<String>,
    /** The words it has only something close to, as they were typed. */
    val corrected: Set<String>,
)

/**
 * What a search is narrowed down to: people, as address book entries, and labels. All of it
 * together, but of [from] any will do: a mail has one sender.
 */
data class SearchFilters(
    val from: Set<EmailUser.Id> = emptySet(),
    /** In any of the header fields -- To, Cc and Bcc alike. */
    val to: Set<EmailUser.Id> = emptySet(),
    /** As the sender or a recipient. */
    val with: Set<EmailUser.Id> = emptySet(),
    val labels: Set<Uuid> = emptySet(),
    /** Of each of these sets one label, see [labelsNamed]; an empty one lets nothing through. */
    val anyLabelOf: List<Set<Uuid>> = emptyList(),
) {
    val isEmpty: Boolean
        get() = from.isEmpty() && to.isEmpty() && with.isEmpty() && labels.isEmpty() && anyLabelOf.isEmpty()

    /** Correlates on [Emails], so it goes into the `where` of a query over that table. */
    fun predicate(): Op<Boolean> {
        var predicate: Op<Boolean> = Op.TRUE
        if (from.isNotEmpty()) predicate = predicate and (Emails.sender inList from)
        for (person in to) predicate = predicate and isRecipient(person)
        for (person in with) predicate = predicate and ((Emails.sender eq person) or isRecipient(person))
        for (label in labels) predicate = predicate and hasLabel(setOf(label))
        for (any in anyLabelOf) predicate = predicate and (if (any.isEmpty()) Op.FALSE else hasLabel(any))
        return predicate
    }

    private fun hasLabel(any: Set<Uuid>): Op<Boolean> = exists(
        EmailLabels.selectAll().where { (EmailLabels.email eq Emails.id) and (EmailLabels.label inList any) }
    )

    // Exists rather than a join: somebody in To and Cc would put the mail in the results twice.
    private fun isRecipient(person: EmailUser.Id): Op<Boolean> = exists(
        EmailRecipients.selectAll().where {
            (EmailRecipients.email eq Emails.id) and (EmailRecipients.emailUser eq person)
        }
    )
}

/**
 * The mails of [userId] that answer [query] and pass [filters], best first. Spam is left out. The
 * words of the query behind `tag:` are not looked at, they belong into the filters.
 *
 * A mail is one text here: the words may be spread over its subject, sender, recipients,
 * attachment names, body and the month it was sent in, in any order. Where a word was found only
 * decides how good the match is.
 *
 * Runs in the caller's transaction and asks up to three times, each time for more, until there are
 * [limit] mails:
 * 1. every word, as a word, the beginning of one or a part of one
 * 2. the same, with the typos corrected -- of a word hardly any mail knows, see [corrections]
 * 3. from three words on, all but one of them -- never one that was asked of the sender or the
 *    recipients, which is a filter
 *
 * What has every word as it was typed stands before anything else, so neither a correction nor an
 * incomplete match ever crowds it out, and the usual search stays at the first question.
 */
fun searchEmails(
    userId: User.Id,
    query: SearchQuery,
    limit: Int,
    filters: SearchFilters = SearchFilters(),
    now: Instant = Clock.System.now(),
): List<EmailMatch> {
    val terms = query.terms
    if (terms.isEmpty()) return emptyList()

    var found = candidates(userId, filters, terms, corrections = emptyMap(), missingAllowed = false)
    // A word inside of others is a weak answer -- "rechung" is in every "Unterbrechung" -- and no
    // reason not to look for what else it may have been meant to be.
    if (found.count { it.beginsWithEveryTerm } < limit) {
        val corrections = corrections(userId, terms)
        if (corrections.isNotEmpty()) found = candidates(userId, filters, terms, corrections, missingAllowed = false)
        if (found.size < limit && terms.count { it.scope == null } >= MIN_TERMS_TO_MISS_ONE) {
            found = candidates(userId, filters, terms, corrections, missingAllowed = true)
        }
    }

    return found
        .map { candidate -> candidate to candidate.score(terms, now) }
        .sortedWith(
            compareBy<Pair<Candidate, Double>> { (candidate, _) -> !candidate.isAsTyped }
                .thenByDescending { (_, score) -> score }
                .thenByDescending { (candidate, _) -> candidate.sent }
        )
        .take(limit)
        .map { (candidate, _) ->
            EmailMatch(
                id = candidate.id,
                missing = candidate.missing.map { it.typed },
                corrected = candidate.corrected.mapTo(HashSet()) { it.typed },
            )
        }
}

private class Candidate(
    val id: Email.Id,
    val sent: Instant,
    /** Best hit of every term per field, parallel to the terms; null where the field has none. */
    val hits: List<Map<Field, HitQuality>>,
    /** How many neighbouring terms also stand next to each other in the mail. */
    val phrases: Int,
    terms: List<SearchTerm>,
    corrections: Map<SearchTerm, List<String>>,
) {
    val missing: List<SearchTerm> = terms.filterIndexed { index, _ -> hits[index].isEmpty() }
    val corrected: List<SearchTerm> = terms.filterIndexed { index, _ ->
        hits[index].isNotEmpty() && hits[index].values.all { it == HitQuality.Typo }
    }

    /** Whether every term is at least the beginning of a word. */
    val beginsWithEveryTerm: Boolean = hits.all { ofTerm -> ofTerm.values.any { it <= HitQuality.Beginning } }

    /** Whether the mail has what was typed, and not merely something that may have been meant. */
    val isAsTyped: Boolean = missing.isEmpty() && corrected.isEmpty() && terms.indices.none { index ->
        terms[index] in corrections && hits[index].values.none { it <= HitQuality.Beginning }
    }

    /**
     * What every term is worth in the best place it was found, a little more for every other
     * place, and for terms that belong together in the mail as they did in the query. A newer mail
     * is the better one among similar matches, but not by enough to beat a better one.
     */
    fun score(terms: List<SearchTerm>, now: Instant): Double {
        var score = phrases * PHRASE_WEIGHT
        for (index in terms.indices) {
            val worth = hits[index].map { (field, quality) -> field.weight * quality.weight }
            val best = worth.maxOrNull() ?: continue
            score += best + (worth.sum() - best) * OTHER_FIELDS_SHARE
        }
        val age = (now - sent).toDouble(DurationUnit.DAYS).coerceAtLeast(0.0)
        if (missing.isNotEmpty()) score *= MISSING_FACTOR
        return score * (1 + RECENCY_BONUS * exp(-age / RECENCY_DAYS))
    }
}

private enum class Field(val weight: Double, val scope: SearchScope? = null) {
    Subject(3.0), Sender(2.5, SearchScope.Sender), Details(1.2, SearchScope.Recipients), Content(1.0), Sent(0.6)
}

private fun candidates(
    userId: User.Id,
    filters: SearchFilters,
    terms: List<SearchTerm>,
    corrections: Map<SearchTerm, List<String>>,
    missingAllowed: Boolean,
): List<Candidate> {
    val content = EmailSearchEntries.content
    val present = terms.map { term ->
        val patterns = listOf(term.pattern()) +
            corrections[term].orEmpty().map { word -> if (term.isOpen) "% $word%" else "% $word %" }
        val anywhere = patterns.map<String, Op<Boolean>> { content like it }.reduce { any, one -> any or one }
        val column = when (term.scope) {
            null -> return@map anywhere
            SearchScope.Sender -> EmailSearchEntries.sender
            SearchScope.Recipients -> EmailSearchEntries.details
            SearchScope.Label -> error("A label is a filter, not a term")
        }
        // Of both: the content has the index, and holds every field.
        anywhere and patterns.map<String, Op<Boolean>> { column like it }.reduce { any, one -> any or one }
    }
    val condition = if (!missingAllowed) present.reduce { all, one -> all and one }
    // Written out as "all but this one" for each: a count of what is there could not use the index.
    else terms.indices
        .filter { terms[it].scope == null }
        .map { left -> present.filterIndexed { index, _ -> index != left }.reduce { all, one -> all and one } }
        .reduce { any, one -> any or one }

    // The body stays in the database: of it, only how well it answers each term is asked. A mail
    // that passes without the term as it was typed has one of its corrections, which needs no
    // asking -- unless it may lack the term altogether.
    val qualities = terms.mapIndexed { index, term ->
        // Where a term with a scope was found is in the short fields, which are read anyway.
        if (term.scope != null) return@mapIndexed intLiteral(NOT_FOUND).alias("quality_$index")
        val case = Case()
            .When(content like "% ${term.folded} %", intLiteral(HitQuality.Whole.ordinal))
            .When(content like "% ${term.folded}%", intLiteral(HitQuality.Beginning.ordinal))
        val inside = if (term.matchesInside) case.When(content like "%${term.folded}%", intLiteral(HitQuality.Inside.ordinal)) else case
        when {
            term !in corrections -> inside.Else(intLiteral(NOT_FOUND))
            missingAllowed -> inside.When(present[index], intLiteral(HitQuality.Typo.ordinal)).Else(intLiteral(NOT_FOUND))
            else -> inside.Else(intLiteral(HitQuality.Typo.ordinal))
        }.alias("quality_$index")
    }
    val phrases = terms.zipWithNext().mapIndexed { index, (first, second) ->
        Case()
            .When(content like "% ${first.folded} ${second.folded}%", intLiteral(1))
            .Else(intLiteral(0))
            .alias("phrase_$index")
    }

    val columns: List<Expression<*>> = listOf(
        Emails.id, Emails.sent,
        EmailSearchEntries.subject, EmailSearchEntries.sender, EmailSearchEntries.details, EmailSearchEntries.sentWords,
    ) + qualities + phrases

    return EmailSearchEntries
        .innerJoin(Emails)
        .innerJoin(ImapAccounts)
        .select(columns)
        .where { (ImapAccounts.user eq userId) and emailIsNotSpam() and filters.predicate() and condition }
        .orderBy(Emails.sent, SortOrder.DESC)
        .limit(MAX_CANDIDATES)
        .map { row ->
            val fields = mapOf(
                Field.Subject to row[EmailSearchEntries.subject].split(' '),
                Field.Sender to row[EmailSearchEntries.sender].split(' '),
                Field.Details to row[EmailSearchEntries.details].split(' '),
                Field.Sent to row[EmailSearchEntries.sentWords].split(' '),
            )
            Candidate(
                id = row[Emails.id].value,
                sent = row[Emails.sent],
                hits = terms.mapIndexed { index, term ->
                    val hits = HashMap<Field, HitQuality>()
                    for ((field, words) in fields) {
                        if (term.scope != null && term.scope != field.scope) continue
                        words.mapNotNull { word -> term.qualityOf(word, typos = term in corrections) }
                            .minOrNull()
                            ?.let { hits[field] = it }
                    }
                    HitQuality.entries.getOrNull(row[qualities[index]])?.let { hits[Field.Content] = it }
                    hits
                },
                phrases = phrases.sumOf { row[it] },
                terms = terms,
                corrections = corrections,
            )
        }
}

/**
 * The words in this user's mails that each term may have been meant to be.
 *
 * Only for a term that hardly any mail has: one that several have is a word, and the ones close
 * to it are others -- "login" is not a misspelled "logic". Compared here rather than in the
 * database, which has no notion of two swapped letters.
 */
private fun corrections(userId: User.Id, terms: List<SearchTerm>): Map<SearchTerm, List<String>> {
    val correctable = terms.filter { term -> term.allowedTypos > 0 && !isKnown(userId, term) }
    if (correctable.isEmpty()) return emptyMap()

    val close = correctable.associateWith { mutableListOf<String>() }
    EmailSearchWords
        .select(EmailSearchWords.word)
        .where {
            (EmailSearchWords.user eq userId) and
                (EmailSearchWords.word.charLength() greaterEq correctable.minOf { it.folded.length - it.allowedTypos })
        }
        .forEach { row ->
            val word = row[EmailSearchWords.word]
            for ((term, words) in close) if (term.qualityOf(word, typos = true) == HitQuality.Typo) words.add(word)
        }

    return close
        .mapValues { (term, words) ->
            val kept = mutableListOf<String>()
            // The shortest first. Of an open term a longer word is asked for along with its
            // beginning, so "rechnung" stands for "rechnungsnummer" as well.
            for (word in words.sortedBy { it.length }) {
                if (kept.size == MAX_CORRECTIONS) break
                if (!term.isOpen || kept.none { word.startsWith(it) }) kept.add(word)
            }
            kept
        }
        .filterValues { it.isNotEmpty() }
}

/** At the beginning of a word, that is: "aple" is in "staple", and still a misspelled "apple". */
private fun isKnown(userId: User.Id, term: SearchTerm): Boolean =
    EmailSearchEntries
        .innerJoin(Emails)
        .innerJoin(ImapAccounts)
        .select(EmailSearchEntries.email)
        .where { (ImapAccounts.user eq userId) and (EmailSearchEntries.content like "% ${term.folded}%") }
        .limit(KNOWN_FROM)
        .count() >= KNOWN_FROM

/** The index folds words to letters and digits, so nothing in here needs escaping. */
private fun SearchTerm.pattern(): String = if (matchesInside) "%$folded%" else "% $folded%"

private const val NOT_FOUND = -1

private const val MIN_TERMS_TO_MISS_ONE = 3

/** What a search ranks at most, newest first: one that finds more than this is not narrowed down yet. */
private const val MAX_CANDIDATES = 2_000

private const val MAX_CORRECTIONS = 25

/** In how many mails a word has to be to pass for one that was meant. A misspelling makes it into one or two. */
private const val KNOWN_FROM = 3

private const val PHRASE_WEIGHT = 0.8
private const val MISSING_FACTOR = 0.6
private const val OTHER_FIELDS_SHARE = 0.15
private const val RECENCY_BONUS = 0.3
private const val RECENCY_DAYS = 180.0
