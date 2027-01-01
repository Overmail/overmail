package es.jvbabi.overmail.server.data.search

import es.jvbabi.overmail.server.database.OvermailDatabase
import es.jvbabi.overmail.server.database.models.Attachments
import es.jvbabi.overmail.server.database.models.Email
import es.jvbabi.overmail.server.database.models.EmailRecipients
import es.jvbabi.overmail.server.database.models.EmailSearchEntries
import es.jvbabi.overmail.server.database.models.EmailSearchWords
import es.jvbabi.overmail.server.database.models.EmailUsers
import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.ImapAccounts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.batchUpsert
import org.jetbrains.exposed.v1.jdbc.select
import org.slf4j.LoggerFactory
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Writes what [EmailSearch] reads: a mail's texts as words, and the words themselves. */
class EmailSearchIndexer(private val database: OvermailDatabase) {

    private val logger = LoggerFactory.getLogger(EmailSearchIndexer::class.java)

    private class Source(
        val id: Uuid,
        val userId: Uuid,
        val subject: String?,
        val senderName: String?,
        val senderAddress: String,
        val sent: Instant,
        val text: String?,
        val html: String?,
    )

    private class Entry(
        val id: Uuid,
        val userId: Uuid,
        val subject: String,
        val sender: String,
        val details: String,
        val sentWords: String,
        val body: String,
    ) {
        /** The fields keep their spaces, so no word of one runs into the next. */
        val content = (subject + sender + details + sentWords + body).replace("  ", " ")
    }

    suspend fun index(emailId: Email.Id) = index(listOf(emailId))

    /**
     * Indexes every mail that has no entry yet, or one from before [VERSION], newest first. Runs
     * once at startup and then has nothing to do: new mails are indexed as they are imported.
     *
     * What bounds it: every mail it looks at comes back with an entry of this version, so the set
     * of mails without one only shrinks.
     */
    suspend fun backfill() {
        var indexed = 0
        // Most words of a batch were in the one before; only the new ones are worth a round trip.
        val known = HashMap<Uuid, MutableSet<String>>()

        try {
            while (true) {
                val ids = database.query {
                    Emails
                        .join(EmailSearchEntries, JoinType.LEFT, Emails.id, EmailSearchEntries.email)
                        .select(Emails.id)
                        .where { EmailSearchEntries.email.isNull() or (EmailSearchEntries.version less VERSION) }
                        .orderBy(Emails.sent to SortOrder.DESC)
                        .limit(BATCH_SIZE)
                        .map { row -> row[Emails.id].value }
                }
                if (ids.isEmpty()) break

                index(ids, known)
                indexed += ids.size
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (cause: Exception) {
            // Not rethrown: the mails that are not indexed are not found, everything else works.
            // The next start goes on where this one stopped.
            logger.warn("Could not index mails for the search: ${cause.message}")
        }

        if (indexed > 0) logger.info("Indexed $indexed mail(s) for the search")
    }

    private suspend fun index(emailIds: List<Uuid>, known: MutableMap<Uuid, MutableSet<String>> = HashMap()) {
        val (sources, details) = database.query {
            val sources = Emails
                .innerJoin(ImapAccounts)
                .innerJoin(EmailUsers)
                .select(
                    Emails.id, ImapAccounts.user, Emails.subject, Emails.senderName, EmailUsers.address,
                    Emails.sent, Emails.textContent, Emails.htmlContent,
                )
                .where { Emails.id inList emailIds }
                .map { row ->
                    Source(
                        id = row[Emails.id].value,
                        userId = row[ImapAccounts.user].value,
                        subject = row[Emails.subject],
                        senderName = row[Emails.senderName],
                        senderAddress = row[EmailUsers.address],
                        sent = row[Emails.sent],
                        text = row[Emails.textContent],
                        html = row[Emails.htmlContent],
                    )
                }

            val details = HashMap<Uuid, MutableList<String?>>()
            EmailRecipients
                .innerJoin(EmailUsers)
                .select(EmailRecipients.email, EmailRecipients.name, EmailUsers.address)
                .where { EmailRecipients.email inList emailIds }
                .forEach { row ->
                    details.getOrPut(row[EmailRecipients.email].value) { mutableListOf() }
                        .addAll(listOf(row[EmailRecipients.name], row[EmailUsers.address]))
                }
            Attachments
                .select(Attachments.email, Attachments.filename)
                .where { Attachments.email inList emailIds }
                .forEach { row ->
                    details.getOrPut(row[Attachments.email].value) { mutableListOf() }.add(row[Attachments.filename])
                }
            sources to details
        }

        // Parsing HTML is processor work, so it happens off the dispatcher the queries run on.
        val entries = withContext(Dispatchers.Default) {
            sources.map { source ->
                Entry(
                    id = source.id,
                    userId = source.userId,
                    subject = foldForIndex(listOf(source.subject)),
                    sender = foldForIndex(listOf(source.senderName, source.senderAddress)),
                    details = foldForIndex(details[source.id].orEmpty()),
                    sentWords = foldForIndex(listOf(sentWords(source.sent))),
                    body = foldForIndex(listOf(readableBody(source.text, source.html))),
                )
            }
        }

        // The words first and on their own: an entry says that the mail is done, its words included.
        for ((userId, ofUser) in entries.groupBy { it.userId }) {
            val seen = known.getOrPut(userId) { HashSet() }
            // Sorted, so two importers writing the same words take the rows in the same order.
            val words = ofUser
                .flatMapTo(HashSet()) { entry -> entry.content.splitToSequence(' ').filter { it.isCorrectable() } }
                .filter { it !in seen }
                .sorted()
            words.chunked(WORDS_PER_STATEMENT).forEach { chunk ->
                database.query {
                    EmailSearchWords.batchInsert(chunk, ignore = true, shouldReturnGeneratedValues = false) { word ->
                        this[EmailSearchWords.user] = userId
                        this[EmailSearchWords.word] = word
                    }
                }
            }
            seen.addAll(words)
        }

        database.query {
            EmailSearchEntries.batchUpsert(entries, shouldReturnGeneratedValues = false) { entry ->
                this[EmailSearchEntries.email] = entry.id
                this[EmailSearchEntries.subject] = entry.subject
                this[EmailSearchEntries.sender] = entry.sender
                this[EmailSearchEntries.details] = entry.details
                this[EmailSearchEntries.sentWords] = entry.sentWords
                this[EmailSearchEntries.content] = entry.content
                this[EmailSearchEntries.version] = VERSION
            }
        }
    }

    /** Only what a typo is ever corrected to, see [allowedTypos]. */
    private fun String.isCorrectable() = length >= 3 && none { it.isDigit() }

    private fun sentWords(sent: Instant): String {
        val date = sent.toLocalDateTime(TimeZone.UTC).date
        return "${date.year} ${MONTHS[date.month.number - 1]}"
    }

    companion object {
        /** Raise it when a mail is read differently than before; every entry is then written again. */
        const val VERSION = 1

        private const val BATCH_SIZE = 50
        private const val WORDS_PER_STATEMENT = 1_000

        /** Both languages the web app speaks. */
        private val MONTHS = listOf(
            "Januar January", "Februar February", "März March", "April", "Mai May", "Juni June",
            "Juli July", "August", "September", "Oktober October", "November", "Dezember December",
        )
    }
}
