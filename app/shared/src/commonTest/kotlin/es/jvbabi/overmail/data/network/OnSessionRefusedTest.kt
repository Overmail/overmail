package es.jvbabi.overmail.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class OnSessionRefusedTest {
    private val refused = mutableListOf<String>()

    private fun client(status: HttpStatusCode, headers: Headers = headersOf(BACKEND_FAMILY_HEADER, BACKEND_FAMILY)) =
        HttpClient(MockEngine { respond("", status, headers) }) {
            onSessionRefused { refused += it }
        }

    @Test
    fun `a 401 from the server names the session it refused`() = runTest {
        client(HttpStatusCode.Unauthorized).get("https://mail.example/api/emails") { bearerAuth("token") }
        assertEquals(listOf("token"), refused)
    }

    @Test
    fun `a 401 from something in front of the server says nothing about the session`() = runTest {
        client(HttpStatusCode.Unauthorized, Headers.Empty).get("https://mail.example/api/emails") { bearerAuth("token") }
        assertEquals(emptyList(), refused)
    }

    @Test
    fun `any other answer leaves the session alone`() = runTest {
        listOf(HttpStatusCode.OK, HttpStatusCode.Forbidden, HttpStatusCode.NotFound, HttpStatusCode.InternalServerError).forEach {
            client(it).get("https://mail.example/api/emails") { bearerAuth("token") }
        }
        assertEquals(emptyList(), refused)
    }

    @Test
    fun `a request without a session has none to refuse`() = runTest {
        client(HttpStatusCode.Unauthorized).get("https://mail.example/api/auth/redeem")
        assertEquals(emptyList(), refused)
    }
}
