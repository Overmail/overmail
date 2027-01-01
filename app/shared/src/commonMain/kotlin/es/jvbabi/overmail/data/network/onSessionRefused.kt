package es.jvbabi.overmail.data.network

import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode

private const val BEARER_PREFIX = "Bearer "

/**
 * Calls [action] with the session token of every request the server answered with a 401: the
 * session was revoked or has expired, and nothing sent with that token will get through again.
 *
 * On the client rather than in `safeRequest { }`, so the streams, the sockets and the pictures
 * count as well. Only the server's own 401 does, see [isResponseFromBackend] -- a proxy or a
 * captive portal says nothing about the session.
 */
fun HttpClientConfig<*>.onSessionRefused(action: suspend (token: String) -> Unit) {
    install(createClientPlugin("SessionRefused") {
        onResponse { response ->
            if (response.status != HttpStatusCode.Unauthorized || !response.isResponseFromBackend()) return@onResponse
            val authorization = response.request.headers[HttpHeaders.Authorization] ?: return@onResponse
            if (authorization.startsWith(BEARER_PREFIX)) action(authorization.removePrefix(BEARER_PREFIX))
        }
    })
}
