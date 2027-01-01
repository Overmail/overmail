package es.jvbabi.overmail.data.repository

import es.jvbabi.overmail.data.network.isResponseFromBackend
import es.jvbabi.overmail.data.network.safeRequest
import es.jvbabi.overmail.data.network.toNetworkException
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.EmailSearchHit
import es.jvbabi.overmail.domain.model.HighlightedText
import es.jvbabi.overmail.domain.model.Label
import es.jvbabi.overmail.domain.model.OvermailAccount
import es.jvbabi.overmail.domain.model.Participant
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.domain.model.SearchSuggestions
import es.jvbabi.overmail.domain.repository.SearchRepository
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** How many people and how many labels are suggested at most. */
private const val SUGGESTION_LIMIT = 6

class SearchRepositoryImpl(private val httpClient: HttpClient) : SearchRepository {

    override suspend fun search(search: EmailSearch, user: OvermailAccount): Result<List<EmailSearchHit>> = safeRequest {
        val response = httpClient.get(URLBuilder(user.homeserver).apply {
            appendPathSegments("api", "emails", "search")
            parameters.append("query", search.text.trim())
            parameters.append("limit", SearchRepository.LIMIT.toString())
            for ((mode, people) in search.people.groupBy { it.mode }) {
                parameters.append(mode.wire, people.joinToString(",") { it.participant.id.toString() })
            }
            if (search.labels.isNotEmpty()) parameters.append("labels", search.labels.joinToString(",") { it.id.toString() })
        }.build()) {
            bearerAuth(user.token)
        }
        if (!response.isResponseFromBackend() || !response.status.isSuccess()) throw response.toNetworkException()

        response.body<ApiEmailSearchResponse>().emails.map { it.toModel(user) }
    }

    override suspend fun suggest(typed: String, user: OvermailAccount): Result<SearchSuggestions> = safeRequest {
        val response = httpClient.get(URLBuilder(user.homeserver).apply {
            appendPathSegments("api", "emails", "search", "suggestions")
            parameters.append("query", typed.trim())
            parameters.append("limit", SUGGESTION_LIMIT.toString())
        }.build()) {
            bearerAuth(user.token)
        }
        if (!response.isResponseFromBackend() || !response.status.isSuccess()) throw response.toNetworkException()

        val body = response.body<ApiSearchSuggestionsResponse>()
        SearchSuggestions(
            people = body.people.matches.map { person ->
                Participant(
                    id = person.id,
                    name = person.name,
                    email = person.address,
                    avatarUrl = person.avatarUrl,
                    avatarPadding = person.avatarPadding,
                    emailCount = 0,
                    overmailAccount = user,
                )
            },
            peopleWords = body.people.words,
            labels = body.labels.matches.map { label ->
                Label(
                    id = label.id,
                    name = label.name,
                    color = parseHexColor(label.color),
                    emailCount = 0,
                    overmailAccount = user,
                )
            },
            labelWords = body.labels.words,
        )
    }
}

private val PersonMode.wire: String
    get() = when (this) {
        PersonMode.Either -> "with"
        PersonMode.From -> "from"
        PersonMode.To -> "to"
    }

/** `GET /api/emails/search`, `http/email/search/emailSearch.kt`. */
@Serializable
private data class ApiEmailSearchResponse(@SerialName("emails") val emails: List<Email>) {
    @Serializable
    data class Email(
        @SerialName("id") val id: Uuid,
        @SerialName("subject") val subject: Text?,
        @SerialName("from") val from: From,
        @SerialName("avatar_url") val avatarUrl: String?,
        @SerialName("avatar_padding") val avatarPadding: Double?,
        @SerialName("date") val date: Instant,
        // Defaulted: a server from before the search knew a mail's text does not send them.
        @SerialName("excerpt") val excerpt: Text? = null,
        @SerialName("missing") val missing: List<String> = emptyList(),
    ) {
        fun toModel(user: OvermailAccount) = EmailSearchHit(
            emailId = id,
            sender = Participant(
                id = id,
                name = from.name?.text,
                email = from.address.text,
                avatarUrl = avatarUrl,
                avatarPadding = avatarPadding,
                emailCount = 0,
                overmailAccount = user,
            ),
            senderName = (from.name ?: from.address).toModel(),
            subject = subject?.toModel()?.takeIf { it.text.isNotBlank() },
            sentAt = date,
            excerpt = excerpt?.toModel(),
            missing = missing,
        )
    }

    @Serializable
    data class From(
        @SerialName("name") val name: Text?,
        @SerialName("address") val address: Text,
    )

    @Serializable
    data class Text(
        @SerialName("text") val text: String,
        @SerialName("matches") val matches: List<Match>,
    ) {
        fun toModel() = HighlightedText(text, matches.map { it.start until it.end })
    }

    @Serializable
    data class Match(
        @SerialName("start") val start: Int,
        /** Exclusive. */
        @SerialName("end") val end: Int,
    )
}

/** `GET /api/emails/search/suggestions`, `http/email/search/searchSuggestions.kt`. */
@Serializable
private data class ApiSearchSuggestionsResponse(
    @SerialName("people") val people: People,
    @SerialName("labels") val labels: Labels,
) {
    @Serializable
    data class People(
        @SerialName("words") val words: Int,
        @SerialName("matches") val matches: List<Person>,
    )

    @Serializable
    data class Labels(
        @SerialName("words") val words: Int,
        @SerialName("matches") val matches: List<Label>,
    )

    @Serializable
    data class Person(
        @SerialName("id") val id: Uuid,
        @SerialName("name") val name: String?,
        @SerialName("address") val address: String,
        @SerialName("avatar_url") val avatarUrl: String?,
        @SerialName("avatar_padding") val avatarPadding: Double?,
    )

    @Serializable
    data class Label(
        @SerialName("id") val id: Uuid,
        @SerialName("name") val name: String,
        @SerialName("color") val color: String,
    )
}
