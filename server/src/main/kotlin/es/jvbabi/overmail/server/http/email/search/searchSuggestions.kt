package es.jvbabi.overmail.server.http.email.search

import es.jvbabi.overmail.server.data.search.searchSuggestions
import es.jvbabi.overmail.server.database.models.EmailAvatars
import es.jvbabi.overmail.server.database.models.EmailUsers
import es.jvbabi.overmail.server.http.api.database
import es.jvbabi.overmail.server.http.api.intQueryParameter
import es.jvbabi.overmail.server.http.api.queryParameter
import es.jvbabi.overmail.server.http.api.requireAuthenticatedUserId
import es.jvbabi.overmail.server.http.avatar.avatarPadding
import es.jvbabi.overmail.server.http.avatar.avatarUrlOrNull
import io.ktor.openapi.JsonSchema
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

private const val DEFAULT_SUGGESTIONS = 4
private const val MAX_SUGGESTIONS = 50

/**
 * What a search can be narrowed down to: `GET /api/emails/search/suggestions?query=abrechnung anna`.
 *
 * Not `GET /api/senders/search` and `GET /api/labels/search`: those are for a field that holds
 * nothing but the name. This one reads a name out of a search, and knows recipients too.
 */
fun Route.searchSuggestionsRoute() {
    authenticate {
        /**
         * Find the people and labels a search ends with.
         *
         * Description: Whoever wrote or received a mail and the labels in use, each by the longest ending of the query that names one; `words` says how long it is. Typos count when nothing is spelled that way. Without a query the ones with the most mails.
         *
         * Tag: Listing
         *
         * Query parameters:
         *   - query [String] What has been typed so far
         *   - limit [Int] How many of each to answer at most, 4 by default and no more than 50
         *
         * Responses:
         *   - 200 [SearchSuggestionsResponse] The people and labels, best first
         *   - 400 [es.jvbabi.overmail.server.http.api.ApiErrorBody] A `limit` that is not a number
         */
        get {
            val userId = call.requireAuthenticatedUserId()
            val typed = call.queryParameter("query").orEmpty()
            val limit = call.intQueryParameter("limit", DEFAULT_SUGGESTIONS, 1..MAX_SUGGESTIONS)

            val response = call.database().query {
                val found = searchSuggestions(userId, typed, limit)
                val pictures = EmailUsers
                    .leftJoin(EmailAvatars)
                    .select(EmailUsers.id, EmailUsers.avatar, EmailAvatars.circlePadding)
                    .where { EmailUsers.id inList found.people.matches.map { it.id } }
                    .associateBy { row -> row[EmailUsers.id].value }

                SearchSuggestionsResponse(
                    people = SearchSuggestionsResponse.People(found.people.words, found.people.matches.map { person ->
                        SearchSuggestionsResponse.Person(
                            id = person.id,
                            name = person.name,
                            address = person.address,
                            avatarUrl = pictures[person.id]?.avatarUrlOrNull(),
                            avatarPadding = pictures[person.id]?.avatarPadding(),
                        )
                    }),
                    labels = SearchSuggestionsResponse.Labels(found.labels.words, found.labels.matches.map { label ->
                        SearchSuggestionsResponse.Label(id = label.id, name = label.name, color = label.color)
                    }),
                )
            }
            call.respond(response)
        }
    }
}

@Serializable
private data class SearchSuggestionsResponse(
    @SerialName("people") val people: People,
    @SerialName("labels") val labels: Labels,
) {
    @Serializable
    data class People(
        @JsonSchema.Description("How many of the last words of the query, separated by spaces, are the person; 0 without a query or a match")
        @SerialName("words") val words: Int,
        @SerialName("matches") val matches: List<Person>,
    )

    @Serializable
    data class Labels(
        @JsonSchema.Description("How many of the last words of the query, separated by spaces, are the label; 0 without a query or a match")
        @SerialName("words") val words: Int,
        @SerialName("matches") val matches: List<Label>,
    )

    @Serializable
    data class Label(
        @SerialName("id") val id: Uuid,
        @SerialName("name") val name: String,
        @SerialName("color") val color: String,
    )

    @Serializable
    data class Person(
        @SerialName("id") val id: Uuid,
        @JsonSchema.Description("The display name they go by most; null when there only ever was a bare address")
        @SerialName("name") val name: String?,
        @SerialName("address") val address: String,
        @JsonSchema.Description("Where their picture is; null when there is none")
        @SerialName("avatar_url") val avatarUrl: String?,
        @JsonSchema.Description("How much of its box the picture gives up on every side to fit a circle, as a fraction; null when it needs none")
        @SerialName("avatar_padding") val avatarPadding: Double?,
    )
}
