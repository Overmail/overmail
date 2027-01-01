package es.jvbabi.overmail.server.http.email.search

import es.jvbabi.overmail.server.data.search.EmailMatch
import es.jvbabi.overmail.server.data.search.Highlighted
import es.jvbabi.overmail.server.data.search.SearchFilters
import es.jvbabi.overmail.server.data.search.SearchQuery
import es.jvbabi.overmail.server.data.search.labelsNamed
import es.jvbabi.overmail.server.data.search.readableBody
import es.jvbabi.overmail.server.data.search.searchEmails
import es.jvbabi.overmail.server.database.models.*
import es.jvbabi.overmail.server.http.api.database
import es.jvbabi.overmail.server.http.api.intQueryParameter
import es.jvbabi.overmail.server.http.api.invalidRequest
import es.jvbabi.overmail.server.http.api.queryParameter
import es.jvbabi.overmail.server.http.api.requireAuthenticatedUserId
import es.jvbabi.overmail.server.http.avatar.avatarPadding
import es.jvbabi.overmail.server.http.avatar.avatarUrlOrNull
import io.ktor.http.Parameters
import io.ktor.openapi.JsonSchema
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.select

private const val DEFAULT_RESULTS = 10
private const val MAX_RESULTS = 50

/**
 * The search: `GET /api/emails/search?query=abrechnung 2026 notion team`.
 *
 * Which mails it finds and in which order is [searchEmails]; this is what a result shows, with the
 * hits marked so the client can highlight them.
 */
fun Route.emailSearch() {
    authenticate {
        /**
         * Search mails.
         *
         * Description: The words may be spread over subject, sender, recipients, attachment names, text and the month a mail was sent in, in any order. Parts of words count, and typos where hardly any mail has the word as it was typed. From three words on a mail may lack one of them, see `missing`. A word behind `von:` or `from:` has to be in the sender, one behind `an:` or `to:` in the recipients, one behind `tag:` or `label:` in the name of a label. Best matches first, with the hits marked; without a query the newest mails that pass the filters. Spam is left out.
         *
         * Tag: Listing
         *
         * Query parameters:
         *   - query [String] What to search for
         *   - from [String] Comma-separated ids of correspondents; the mail is from one of them
         *   - to [String] Comma-separated ids of correspondents; the mail is addressed to every one of them
         *   - with [String] Comma-separated ids of correspondents; every one of them wrote or received the mail
         *   - labels [String] Comma-separated ids of labels; the mail carries every one of them
         *   - limit [Int] How many mails to answer at most, 10 by default and no more than 50
         *
         * Responses:
         *   - 200 [EmailSearchResponse] The matches, best first
         *   - 400 [es.jvbabi.overmail.server.http.api.ApiErrorBody] A `limit` that is not a number, or a correspondent or label that is not an id
         */
        get {
            val userId = call.requireAuthenticatedUserId()
            val typed = call.queryParameter("query").orEmpty()
            val limit = call.intQueryParameter("limit", DEFAULT_RESULTS, 1..MAX_RESULTS)

            val picked = searchFilters(call.request.queryParameters)

            val emails = call.database().query {
                val query = SearchQuery(typed)
                val filters = picked.copy(anyLabelOf = labelsNamed(userId, query))
                // A filter on its own is an answer too, whatever else is only begun to be typed.
                val matches = if (typed.isEmpty() || (query.isEmpty && !filters.isEmpty)) newestEmails(userId, filters, limit)
                else searchEmails(userId, query, limit, filters)
                searchResults(query, matches)
            }

            call.respond(EmailSearchResponse(emails))
        }
    }
}

/** Read out in one helper, see `mailFilter`: the OpenAPI plugin allows a handler to call one only once. */
private fun searchFilters(parameters: Parameters): SearchFilters {
    val ids = listOf("from", "to", "with", "labels").associateWith { name ->
        parameters[name].orEmpty().split(',').filter { it.isNotBlank() }.mapTo(LinkedHashSet()) { id ->
            Uuid.parseOrNull(id.trim()) ?: invalidRequest(name, "is not an id", id)
        }
    }
    return SearchFilters(
        from = ids.getValue("from"),
        to = ids.getValue("to"),
        with = ids.getValue("with"),
        labels = ids.getValue("labels"),
    )
}

/** What there is to pick from before anything was typed. */
private fun newestEmails(userId: User.Id, filters: SearchFilters, limit: Int): List<EmailMatch> = Emails
    .leftJoin(ImapAccounts)
    .select(Emails.id)
    .where { ImapAccounts.user eq userId }
    .andWhere { emailIsNotSpam() and filters.predicate() }
    .orderBy(Emails.sent, SortOrder.DESC)
    .limit(limit)
    .map { row -> EmailMatch(row[Emails.id].value, missing = emptyList(), corrected = emptySet()) }

/** [matches] as they are shown, in their order. */
private fun searchResults(query: SearchQuery, matches: List<EmailMatch>): List<EmailSearchResponse.Email> {
    if (matches.isEmpty()) return emptyList()
    val ids = matches.map { it.id }

    // Selected column by column instead of through the Email entity: that one reads raw_content
    // with every row, which is the whole mail source.
    val rows = Emails
        .leftJoin(EmailUsers)
        .leftJoin(EmailAvatars)
        .select(
            Emails.id,
            Emails.subject,
            Emails.senderName,
            Emails.sent,
            Emails.textContent,
            Emails.htmlContent,
            EmailUsers.address,
            EmailUsers.avatar,
            EmailAvatars.circlePadding,
        )
        .where { Emails.id inList ids }
        .associateBy { row -> row[Emails.id].value }

    val recipients = EmailRecipients
        .leftJoin(EmailUsers)
        .select(EmailRecipients.email, EmailRecipients.name, EmailUsers.address)
        .where { EmailRecipients.email inList ids }
        .andWhere { EmailRecipients.type eq EmailRecipientType.RECIPIENT }
        .map { row -> row[EmailRecipients.email].value to (row[EmailRecipients.name] ?: row[EmailUsers.address]) }
        .groupBy({ (emailId, _) -> emailId }, { (_, recipient) -> recipient })

    return matches.mapNotNull { match ->
        val row = rows[match.id] ?: return@mapNotNull null
        EmailSearchResponse.Email(
            id = match.id,
            subject = row[Emails.subject]?.let { matchable(query.highlight(it, match.corrected)) },
            from = EmailSearchResponse.Email.From(
                name = row[Emails.senderName]?.let { matchable(query.highlight(it, match.corrected, isSender = true)) },
                address = matchable(query.highlight(row[EmailUsers.address], match.corrected, isSender = true)),
            ),
            avatarUrl = row.avatarUrlOrNull(),
            avatarPadding = row.avatarPadding(),
            to = recipients[match.id].orEmpty(),
            date = row[Emails.sent].toString(),
            excerpt = readableBody(row[Emails.textContent], row[Emails.htmlContent])
                .takeIf { it.isNotEmpty() }
                ?.let { matchable(query.excerpt(it, match.corrected)) },
            missing = match.missing,
        )
    }
}

private fun matchable(highlighted: Highlighted) = EmailSearchResponse.Email.MatchableString(
    text = highlighted.text,
    matches = highlighted.matches.map { range ->
        // end is exclusive, ready for String.slice on the client.
        EmailSearchResponse.Email.MatchableString.Match(start = range.first, end = range.last + 1)
    },
)

@Serializable
private data class EmailSearchResponse(
    @SerialName("emails") val emails: List<Email>
) {
    @Serializable
    data class Email(
        @SerialName("id") val id: Uuid,
        @SerialName("subject") val subject: MatchableString?,
        @SerialName("from") val from: From,
        @JsonSchema.Description("Where the picture of the sender is; null when there is none")
        @SerialName("avatar_url") val avatarUrl: String?,
        @JsonSchema.Description("How much of its box the picture gives up on every side to fit a circle, as a fraction; null when it needs none")
        @SerialName("avatar_padding") val avatarPadding: Double?,
        @JsonSchema.Description("The recipients, by name where the mail gave one")
        @SerialName("to") val to: List<String>,
        @JsonSchema.Description("When it was sent, as ISO-8601")
        @SerialName("date") val date: String,
        @JsonSchema.Description("The stretch of the text that says most about why the mail was found, its beginning when the text has none of the words; null for a mail without text")
        @SerialName("excerpt") val excerpt: MatchableString?,
        @JsonSchema.Description("The words of the query the mail was found without, as they were typed")
        @SerialName("missing") val missing: List<String>,
    ) {
        @Serializable
        data class From(
            @SerialName("name") val name: MatchableString?,
            @SerialName("address") val address: MatchableString,
        )

        @Serializable
        data class MatchableString(
            @SerialName("text") val text: String,
            @SerialName("matches") val matches: List<Match>
        ) {
            @Serializable
            data class Match(
                @JsonSchema.Description("Where a hit starts, in characters")
                @SerialName("start") val start: Int,
                @JsonSchema.Description("Where it ends, exclusive")
                @SerialName("end") val end: Int
            )
        }
    }
}
