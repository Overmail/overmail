package es.jvbabi.overmail.server.data.search

import es.jvbabi.overmail.server.database.models.EmailRecipients
import es.jvbabi.overmail.server.database.models.EmailUser
import es.jvbabi.overmail.server.database.models.EmailUsers
import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.User
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.math.ln

/** Who was found in what somebody is typing. */
data class PeopleMatch(
    /** How many of the last words the people were found by, words being what has space around it. */
    val words: Int,
    /** Best first. */
    val people: List<Person>,
) {
    data class Person(val id: EmailUser.Id, val name: String?, val address: String)
}

/**
 * The correspondents of [userId] -- whoever wrote or was written to -- that [typed] ends with.
 *
 * Ends with, because a name is typed in the middle of a search: in "invoice 2026 anna smith" the
 * person is "anna smith". The longest ending that is somebody wins, and typos in it are only looked
 * at when nobody is spelled that way. Nothing typed is the ones there is the most mail with.
 *
 * Runs in the caller's transaction.
 */
fun searchPeople(userId: User.Id, typed: String, limit: Int): PeopleMatch {
    val known = correspondents(userId)
    val words = typed.trim().split(WORD_BREAK).filter { it.isNotEmpty() }
    if (words.isEmpty()) {
        return PeopleMatch(0, known.sortedByDescending { it.mails }.take(limit).map { it.person })
    }

    for (count in minOf(words.size, MAX_NAME_WORDS) downTo 1) {
        val terms = SearchQuery(words.takeLast(count).joinToString(" "), prefixes = false).terms
        if (terms.isEmpty()) continue

        for (typos in listOf(false, true)) {
            val found = known
                .mapNotNull { correspondent -> correspondent.score(terms, typos)?.let { correspondent to it } }
                .sortedByDescending { (_, score) -> score }
                .take(limit)
                .map { (correspondent, _) -> correspondent.person }
            if (found.isNotEmpty()) return PeopleMatch(count, found)
        }
    }
    return PeopleMatch(0, emptyList())
}

private class Correspondent(val person: PeopleMatch.Person, names: List<String>, val mails: Long) {
    /** One text per name, each with the address: first and last name have to be of the same one. */
    private val texts: List<List<String>> = names.ifEmpty { listOf("") }
        .map { name -> foldForIndex(listOf(name, person.address)).trim().split(' ') }

    /** How well every one of [terms] is answered, or null when one is not. */
    fun score(terms: List<SearchTerm>, typos: Boolean): Double? = texts
        .mapNotNull { words ->
            terms.map { term -> words.mapNotNull { term.qualityOf(it, typos) }.minOrNull() ?: return@mapNotNull null }
                .sumOf { it.weight } / terms.size
        }
        .maxOrNull()
        // Among similar matches whoever there is more mail with.
        ?.let { it + ln(1.0 + mails) * FREQUENCY_WEIGHT }
}

private fun correspondents(userId: User.Id): List<Correspondent> {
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
            Correspondent(
                person = PeopleMatch.Person(id, byUse.firstOrNull()?.first, row[EmailUsers.address]),
                // An address many people write through -- GitHub's notifications carry the name of
                // whoever caused them -- is none of those people.
                names = byUse.filter { (_, count) -> count * MIN_NAME_SHARE >= mails }.map { (name, _) -> name },
                mails = mails,
            )
        }
}

private val WORD_BREAK = Regex("\\s+")
private const val MAX_NAME_WORDS = 4
private const val FREQUENCY_WEIGHT = 0.03

/** One in this many mails of an address has to carry a name for it to be theirs. */
private const val MIN_NAME_SHARE = 10
