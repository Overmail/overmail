package es.jvbabi.overmail.server.data.search

import es.jvbabi.overmail.server.database.models.EmailLabels
import es.jvbabi.overmail.server.database.models.EmailRecipients
import es.jvbabi.overmail.server.database.models.EmailUser
import es.jvbabi.overmail.server.database.models.EmailUsers
import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.Labels
import es.jvbabi.overmail.server.database.models.User
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.math.ln
import kotlin.uuid.Uuid

/** What was found in what somebody is typing. */
class SearchSuggestions(val people: People, val labels: Labels) {
    /** [words] is how many of the last words they were found by, words being what has space around it. */
    data class People(val words: Int, val matches: List<Person>)

    data class Labels(val words: Int, val matches: List<Label>)

    data class Person(val id: EmailUser.Id, val name: String?, val address: String)
    data class Label(val id: Uuid, val name: String, val color: String)
}

/**
 * What the search of [userId] can be narrowed down to, going by what [typed] ends with: the
 * correspondents, whoever wrote or was written to, and the labels. At most [limit] of each.
 *
 * Ends with, because a name is typed in the middle of a search: in "invoice 2026 anna smith" the
 * person is "anna smith". The longest ending that is somebody wins, and typos in it are only looked
 * at when nobody is spelled that way. Nothing typed is the ones there is the most mail with.
 *
 * Runs in the caller's transaction.
 */
fun searchSuggestions(userId: User.Id, typed: String, limit: Int): SearchSuggestions {
    val people = correspondents(userId)
    val (personWords, foundPeople) = endingOf(typed, people.values.map { it.second }, limit)

    val labels = labelsInUse(userId)
    val (labelWords, foundLabels) = endingOf(typed, labels.values.map { it.second }, limit)

    return SearchSuggestions(
        people = SearchSuggestions.People(personWords, foundPeople.map { people.getValue(it).first }),
        labels = SearchSuggestions.Labels(labelWords, foundLabels.map { labels.getValue(it).first }),
    )
}

/** How many words at the end of [typed] name some of [known], and the ids of those, best first. */
private fun endingOf(typed: String, known: List<Named>, limit: Int): Pair<Int, List<Uuid>> {
    val words = typed.trim().split(WORD_BREAK).filter { it.isNotEmpty() }
    if (words.isEmpty()) return 0 to known.sortedByDescending { it.mails }.take(limit).map { it.id }

    for (count in minOf(words.size, MAX_NAME_WORDS) downTo 1) {
        val terms = SearchQuery(words.takeLast(count).joinToString(" "), prefixes = false).terms
        if (terms.isEmpty()) continue

        for (typos in listOf(false, true)) {
            val found = known
                .mapNotNull { named -> named.score(terms, typos)?.let { named.id to it } }
                .sortedByDescending { (_, score) -> score }
                .take(limit)
                .map { (id, _) -> id }
            if (found.isNotEmpty()) return count to found
        }
    }
    return 0 to emptyList()
}

/** Something with a name to be found by, or several: all words typed have to be in the same one. */
private class Named(val id: Uuid, names: List<String>, val mails: Long) {
    private val texts: List<List<String>> = names.map { name -> foldForIndex(listOf(name)).trim().split(' ') }

    /** How well every one of [terms] is answered, or null when one is not. */
    fun score(terms: List<SearchTerm>, typos: Boolean): Double? = texts
        .mapNotNull { words ->
            terms.map { term -> words.mapNotNull { term.qualityOf(it, typos) }.minOrNull() ?: return@mapNotNull null }
                .sumOf { it.weight } / terms.size
        }
        .maxOrNull()
        // Among similar matches the one there is more mail with.
        ?.let { it + ln(1.0 + mails) * FREQUENCY_WEIGHT }
}

private fun labelsInUse(userId: User.Id): Map<Uuid, Pair<SearchSuggestions.Label, Named>> {
    val mails = EmailLabels.id.count()
    return Labels
        .innerJoin(EmailLabels)
        .select(Labels.id, Labels.name, Labels.color, mails)
        .where { Labels.owner eq userId }
        .groupBy(Labels.id, Labels.name, Labels.color)
        .associate { row ->
            val id = row[Labels.id].value
            val name = row[Labels.name]
            id to (SearchSuggestions.Label(id, name, row[Labels.color]) to Named(id, listOf(name), row[mails]))
        }
}

/**
 * For every word of [query] behind `tag:`, the labels of [userId] it may mean: the ones with the
 * word in their name, or with one close to it when there are none.
 */
internal fun labelsNamed(userId: User.Id, query: SearchQuery): List<Set<Uuid>> {
    if (query.labelTerms.isEmpty()) return emptyList()
    val names = Labels
        .select(Labels.id, Labels.name)
        .where { Labels.owner eq userId }
        .map { row -> row[Labels.id].value to foldForIndex(listOf(row[Labels.name])).trim().split(' ') }

    return query.labelTerms.map { term ->
        listOf(false, true).firstNotNullOfOrNull { typos ->
            names
                .filter { (_, words) -> words.any { term.qualityOf(it, typos) != null } }
                .mapTo(HashSet()) { (id, _) -> id }
                .takeIf { it.isNotEmpty() }
        }.orEmpty()
    }
}

private fun correspondents(userId: User.Id): Map<Uuid, Pair<SearchSuggestions.Person, Named>> {
    // Per address every name it went by, with how many mails each was in.
    val names = HashMap<EmailUser.Id, HashMap<String?, Long>>()
    fun add(id: EmailUser.Id, name: String?, mails: Long) {
        names.getOrPut(id) { HashMap() }.merge(name?.takeIf { it.isNotBlank() }, mails, Long::plus)
    }

    val sent = Emails.id.count()
    Emails
        .innerJoin(EmailUsers)
        .select(EmailUsers.id, Emails.senderName, sent)
        .where { EmailUsers.user eq userId }
        .groupBy(EmailUsers.id, Emails.senderName)
        .forEach { row -> add(row[EmailUsers.id].value, row[Emails.senderName], row[sent]) }

    val received = EmailRecipients.id.count()
    EmailRecipients
        .innerJoin(EmailUsers)
        .select(EmailUsers.id, EmailRecipients.name, received)
        .where { EmailUsers.user eq userId }
        .groupBy(EmailUsers.id, EmailRecipients.name)
        .forEach { row -> add(row[EmailUsers.id].value, row[EmailRecipients.name], row[received]) }

    return EmailUsers
        .select(EmailUsers.id, EmailUsers.address)
        .where { EmailUsers.user eq userId }
        .mapNotNull { row ->
            val id = row[EmailUsers.id].value
            // Nobody without a mail: filtering by them finds nothing.
            val variants = names[id] ?: return@mapNotNull null
            val mails = variants.values.sum()
            val byUse = variants.entries
                .mapNotNull { (name, count) -> name?.let { it to count } }
                .sortedByDescending { (_, count) -> count }
            val address = row[EmailUsers.address]
            val person = SearchSuggestions.Person(id, byUse.firstOrNull()?.first, address)
            id to (person to Named(
                id = id,
                // Each with the address, so a name and a domain may be mixed. An address many people write through -- GitHub's notifications carry the name of
                // whoever caused them -- is none of those people.
                names = byUse
                    .filter { (_, count) -> count * MIN_NAME_SHARE >= mails }
                    .map { (name, _) -> "$name $address" }
                    .ifEmpty { listOf(address) },
                mails = mails,
            ))
        }
        .toMap()
}

private val WORD_BREAK = Regex("\\s+")
private const val MAX_NAME_WORDS = 4
private const val FREQUENCY_WEIGHT = 0.03

/** One in this many mails of an address has to carry a name for it to be theirs. */
private const val MIN_NAME_SHARE = 10
