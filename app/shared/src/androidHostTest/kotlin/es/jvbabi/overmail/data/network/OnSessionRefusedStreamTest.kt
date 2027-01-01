package es.jvbabi.overmail.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.http.Url
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** What the mock engine cannot do: streams and sockets, on the engine Android uses. */
class OnSessionRefusedStreamTest {
    private val refused = CopyOnWriteArrayList<String>()

    private val client = HttpClient(CIO) {
        install(SSE)
        install(WebSockets)
        onSessionRefused { refused += it }
    }

    /** Answers every request with the server's 401. */
    private val server = ServerSocket(0).also { socket ->
        thread(isDaemon = true) {
            try {
                while (true) socket.accept().use { connection ->
                    val request = connection.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    connection.getOutputStream().write(
                        ("HTTP/1.1 401 Unauthorized\r\n$BACKEND_FAMILY_HEADER: $BACKEND_FAMILY\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                }
            } catch (_: SocketException) {
                // Closed, the test is over.
            }
        }
    }

    @AfterTest
    fun tearDown() {
        client.close()
        server.close()
    }

    @Test
    fun `a refused event stream names the session and is not opened again`() = runBlocking {
        withTimeout(10.seconds) {
            client.followServerSentEvents(Url("http://127.0.0.1:${server.localPort}/changes"), "token", what = "The test") {}
        }
        assertEquals(listOf("token"), refused.toList())
    }

    @Test
    fun `a refused web socket names the session`() = runBlocking {
        withTimeout(10.seconds) {
            safeRequest {
                client.webSocket("ws://127.0.0.1:${server.localPort}/socket", request = { bearerAuth("token") }) {}
            }
        }
        assertEquals(listOf("token"), refused.toList())
    }
}
