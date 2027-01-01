package es.jvbabi.overmail.server.http.email.search

import es.jvbabi.overmail.server.data.search.searchPeople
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

private const val DEFAULT_PEOPLE = 4
private const val MAX_PEOPLE = 50

/**
 * Whom a search can be narrowed down to: `GET /api/emails/search/people?query=abrechnung anna`.
 *
 * Not `GET /api/senders/search`: that one is for picking somebody who has written, by a field that
 * holds nothing but their name. This one reads a name out of a search, and knows recipients too.
 */
fun Route.peopleSearch() {
    authenticate {
        /**
         * Find the correspondents a search ends with.
         *
         * Description: Whoever wrote or received a mail, by the longest ending of the query that is somebody's name or address; `words` says how long it is. Typos count when nobody is spelled that way. Without a query the ones with the most mails.
         *
         * Tag: Listing
         *
         * Query parameters:
         *   - query [String] What has been typed so far
         *   - limit [Int] How many people to answer at most, 4 by default and no more than 50
         *
         * Responses:
         *   - 200 [PeopleSearchResponse] The people, best first
         *   - 400 [es.jvbabi.overmail.server.http.api.ApiErrorBody] A `limit` that is not a number
         */
        get {
            val userId = call.requireAuthenticatedUserId()
            val typed = call.queryParameter("query").orEmpty()
            val limit = call.intQueryParameter("limit", DEFAULT_PEOPLE, 1..MAX_PEOPLE)

            val response = call.database().query {
                val match = searchPeople(userId, typed, limit)
                val pictures = EmailUsers
                    .leftJoin(EmailAvatars)
                    .select(EmailUsers.id, EmailUsers.avatar, EmailAvatars.circlePadding)
                    .where { EmailUsers.id inList match.people.map { it.id } }
                    .associateBy { row -> row[EmailUsers.id].value }

                PeopleSearchResponse(
                    words = match.words,
                    people = match.people.map { person ->
                        PeopleSearchResponse.Person(
                            id = person.id,
                            name = person.name,
                            address = person.address,
                            avatarUrl = pictures[person.id]?.avatarUrlOrNull(),
                            avatarPadding = pictures[person.id]?.avatarPadding(),
                        )
                    },
                )
            }
            call.respond(response)
        }
    }
}

@Serializable
private data class PeopleSearchResponse(
    @JsonSchema.Description("How many of the last words of the query, separated by spaces, are the person; 0 without a query or a match")
    @SerialName("words") val words: Int,
    @SerialName("people") val people: List<Person>,
) {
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
