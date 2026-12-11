package es.jvbabi.overmail.server.http.users.me.inboxes.item

import es.jvbabi.overmail.server.database.models.ImapAccounts
import es.jvbabi.overmail.server.http.api.database
import es.jvbabi.overmail.server.http.api.invalidRequest
import es.jvbabi.overmail.server.http.api.notFound
import es.jvbabi.overmail.server.http.api.requireAuthenticatedUserId
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.JsonSchema
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.put
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Colours a mailbox: `PUT /api/users/me/inboxes/{inboxId}/color`.
 *
 * A route of its own for the same reason as the name: the save next door looks into the mailbox and
 * restarts the importer, and a colour has nothing to do with either.
 */
fun Route.setInboxColor() {
    authenticate {
        /**
         * Change the colour of an inbox.
         *
         * Description: Only the colour changes; the connection, the folders and the importer are left alone.
         *
         * Tag: Inboxes
         *
         * Body: [InboxColorRequest] The colour
         *
         * Responses:
         *   - 200 [InboxColorResponse] The colour as it is stored
         *   - 400 [es.jvbabi.overmail.server.http.api.ApiErrorBody] A colour that is not `#rrggbb`
         */
        put {
            val userId = call.requireAuthenticatedUserId()
            val inboxId = inboxIdFromPath(call.parameters["inboxId"])
            val color = call.receive<InboxColorRequest>().color?.let(::parseInboxColor)

            // Owner and write in one statement: a mailbox that is not this user's matches nothing.
            val changed = call.database().query {
                ImapAccounts.update({ (ImapAccounts.id eq inboxId) and (ImapAccounts.user eq userId) }) {
                    it[ImapAccounts.color] = color
                }
            }
            if (changed == 0) notFound("inbox", inboxId.toString())

            call.respond(HttpStatusCode.OK, InboxColorResponse(color = color?.let(::inboxColorHex)))
        }
    }
}

/** `#rrggbb`, case-insensitive, into the RGB value [ImapAccounts.color] stores; 400 otherwise. */
internal fun parseInboxColor(raw: String): Int {
    val digits = raw.trim().removePrefix("#")
    // Checked digit by digit: toInt(16) would take a sign as well.
    if (digits.length != 6 || !digits.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) {
        invalidRequest("color", "is not a colour in the form #rrggbb", raw)
    }
    return digits.toInt(16)
}

/** The stored RGB value as the wire carries it, `#rrggbb` in lower case. */
internal fun inboxColorHex(color: Int): String = "#%06x".format(color and 0xFFFFFF)

@Serializable
private data class InboxColorRequest(
    @JsonSchema.Description("`#rrggbb`; null takes the colour away again")
    @SerialName("color") val color: String? = null,
)

@Serializable
private data class InboxColorResponse(
    @JsonSchema.Description("`#rrggbb` in lower case; null for an inbox without a colour")
    @SerialName("color") val color: String?,
)
