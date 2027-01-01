package es.jvbabi.overmail.data.repository

import es.jvbabi.overmail.data.network.BACKEND_FAMILY
import es.jvbabi.overmail.data.network.BACKEND_FAMILY_HEADER
import es.jvbabi.overmail.domain.model.AiPrompt
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.HighlightedText
import es.jvbabi.overmail.domain.model.PersonFilter
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.page.home.components.search.ACCOUNT
import es.jvbabi.overmail.page.home.components.search.ANNA
import es.jvbabi.overmail.page.home.components.search.BEN
import es.jvbabi.overmail.page.home.components.search.CLEO
import es.jvbabi.overmail.page.home.components.search.UNI
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** What goes over the wire: the parameters and answers of `http/email/search/` and the body of `message.kt` on the server. */
class SearchRepositoryImplTest {
    private lateinit var request: HttpRequestData
    private var requestBody = ""

    private fun client(body: String, status: HttpStatusCode = HttpStatusCode.OK) = HttpClient(MockEngine { asked ->
        request = asked
        requestBody = asked.body.toByteArray().decodeToString()
        respond(
            body,
            status,
            headersOf(
                BACKEND_FAMILY_HEADER to listOf(BACKEND_FAMILY),
                HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
            ),
        )
    }) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }

    @Test
    fun `a search is asked for by its words and filters and its hits are read`() = runTest {
        val repository = SearchRepositoryImpl(
            client(
                """
                {"emails": [
                  {"id": "00000000-0000-0003-0000-000000000001",
                   "subject": {"text": "Ihre Rechnung", "matches": [{"start": 5, "end": 13}]},
                   "from": {"name": null, "address": {"text": "a@example.com", "matches": []}},
                   "avatar_url": "/api/avatars/1", "avatar_padding": 0.1, "to": ["Ben"],
                   "date": "2026-12-07T10:00:00Z",
                   "excerpt": {"text": "…liegt bei", "matches": []}, "missing": ["strom"]},
                  {"id": "00000000-0000-0003-0000-000000000002", "subject": null,
                   "from": {"name": {"text": "Anna", "matches": []}, "address": {"text": "a@example.com", "matches": []}},
                   "avatar_url": null, "avatar_padding": null, "to": [], "date": "2026-12-06T10:00:00Z"}
                ]}
                """
            )
        )

        val hits = repository.search(
            EmailSearch(
                text = " rechnung strom ",
                people = listOf(PersonFilter(ANNA, PersonMode.From), PersonFilter(BEN, PersonMode.Either), PersonFilter(CLEO, PersonMode.From)),
                labels = listOf(UNI),
            ),
            ACCOUNT,
        ).getOrThrow()

        assertEquals("/api/emails/search", request.url.encodedPath)
        assertEquals("rechnung strom", request.url.parameters["query"])
        assertEquals("50", request.url.parameters["limit"])
        assertEquals("${ANNA.id},${CLEO.id}", request.url.parameters["from"])
        assertEquals("${BEN.id}", request.url.parameters["with"])
        assertNull(request.url.parameters["to"])
        assertEquals("${UNI.id}", request.url.parameters["labels"])

        assertEquals(HighlightedText("Ihre Rechnung", listOf(5..12)), hits[0].subject)
        assertEquals("a@example.com", hits[0].senderName.text)
        assertEquals(Instant.parse("2026-12-07T10:00:00Z"), hits[0].sentAt)
        assertEquals(listOf("strom"), hits[0].missing)
        assertEquals("Anna", hits[1].senderName.text)
        assertNull(hits[1].subject)
        assertNull(hits[1].excerpt)
    }

    @Test
    fun `suggestions say how many words they were found by`() = runTest {
        val suggestions = SearchRepositoryImpl(
            client(
                """
                {"people": {"words": 2, "matches": [{"id": "${ANNA.id}", "name": "Anna Berg", "address": "a@example.com", "avatar_url": null, "avatar_padding": null}]},
                 "labels": {"words": 1, "matches": [{"id": "${UNI.id}", "name": "Uni", "color": "#FF0000"}]}}
                """
            )
        ).suggest("plan anna berg", ACCOUNT).getOrThrow()

        assertEquals("/api/emails/search/suggestions", request.url.encodedPath)
        assertEquals("plan anna berg", request.url.parameters["query"])
        assertEquals(2 to listOf("Anna Berg"), suggestions.peopleWords to suggestions.people.map { it.displayName })
        assertEquals(1 to listOf(UNI.id), suggestions.labelWords to suggestions.labels.map { it.id })
    }

    @Test
    fun `a server that fails is a failure`() = runTest {
        assertTrue(SearchRepositoryImpl(client("", HttpStatusCode.InternalServerError)).search(EmailSearch("x"), ACCOUNT).isFailure)
    }

    @Test
    fun `a question is sent in segments and only a search names its purpose`() = runTest {
        val answer = """{"chat_id": "${ANNA.id}", "message_id": "${ANNA.id}", "answer_message_id": "${ANNA.id}"}"""
        val repository = AiChatRepositoryImpl(client(answer))

        repository.send(null, AiPrompt("Hallo"), ACCOUNT).getOrThrow()
        assertEquals(
            Json.parseToJsonElement("""{"chat_id": null, "prompt": {"type": "normal", "segments": [{"type": "text", "content": "Hallo"}]}}"""),
            Json.parseToJsonElement(requestBody),
        )

        repository.send(
            null,
            AiPrompt(
                listOf(AiPrompt.Segment.Text("Von: "), AiPrompt.Segment.Person(ANNA), AiPrompt.Segment.Label(UNI)),
                AiPrompt.Purpose.Search,
            ),
            ACCOUNT,
        ).getOrThrow()
        assertEquals(
            Json.parseToJsonElement(
                """{"chat_id": null, "prompt": {"type": "normal", "purpose": "search", "segments": [
                    {"type": "text", "content": "Von: "}, {"type": "sender", "id": "${ANNA.id}"}, {"type": "label", "id": "${UNI.id}"}]}}"""
            ),
            Json.parseToJsonElement(requestBody),
        )
    }
}
