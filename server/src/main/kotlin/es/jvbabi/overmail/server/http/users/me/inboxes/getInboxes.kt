package es.jvbabi.overmail.server.http.users.me.inboxes

import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.ImapAccountFolderSyncs
import es.jvbabi.overmail.server.database.models.ImapAccounts
import es.jvbabi.overmail.server.database.models.OAuthGrants
import es.jvbabi.overmail.server.http.api.database
import es.jvbabi.overmail.server.http.api.requireAuthenticatedUserId
import es.jvbabi.overmail.server.http.users.me.inboxes.item.inboxColorHex
import io.ktor.openapi.JsonSchema
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The mailboxes this user has connected: `GET /api/users/me/inboxes`.
 *
 * What the settings screen lists, and what a freshly created inbox is re-read into. The password
 * is not in here and never will be -- nothing on a screen needs it, and the row is the only place
 * it belongs.
 */
fun Route.getInboxes() {
    authenticate {
        /**
         * List the connected inboxes.
         *
         * Description: By login, with the synced folders and how many mails were imported. Never with the password.
         *
         * Tag: Inboxes
         *
         * Responses:
         *   - 200 [InboxesResponse] The inboxes
         */
        get {
            val userId = call.requireAuthenticatedUserId()

            val inboxes = call.database().query {
                val accounts = ImapAccounts
                    .select(
                        ImapAccounts.id,
                        ImapAccounts.name,
                        ImapAccounts.host,
                        ImapAccounts.port,
                        ImapAccounts.username,
                        ImapAccounts.isPaused,
                        ImapAccounts.color,
                    )
                    .where { ImapAccounts.user eq userId }
                    .orderBy(ImapAccounts.username to SortOrder.ASC)
                    .map { row ->
                        InboxesResponse.Inbox(
                            id = row[ImapAccounts.id].value,
                            name = row[ImapAccounts.name],
                            host = row[ImapAccounts.host],
                            port = row[ImapAccounts.port],
                            username = row[ImapAccounts.username],
                            isPaused = row[ImapAccounts.isPaused],
                            color = row[ImapAccounts.color]?.let(::inboxColorHex),
                            folders = emptyList(),
                            emailCount = 0L,
                            oauthProvider = null,
                            requiresReauthentication = false,
                        )
                    }

                // One query for every account's mails rather than one per account, same as the
                // folders below: the number of queries should not depend on how many mailboxes
                // somebody has. The count is what a delete has to warn about.
                val mailsByAccount = if (accounts.isEmpty()) emptyMap() else Emails
                    .select(Emails.imapAccount, Emails.id.count())
                    .where { Emails.imapAccount inList accounts.map { it.id } }
                    .groupBy(Emails.imapAccount)
                    .associate { it[Emails.imapAccount].value to it[Emails.id.count()] }

                // One query for every account's folders rather than one per account: the list is
                // short, but the number of queries should not depend on how many mailboxes
                // somebody has.
                val foldersByAccount = if (accounts.isEmpty()) emptyMap() else ImapAccountFolderSyncs
                    .selectAll()
                    .where { ImapAccountFolderSyncs.imapAccount inList accounts.map { it.id } }
                    .orderBy(ImapAccountFolderSyncs.folder to SortOrder.ASC)
                    .groupBy({ it[ImapAccountFolderSyncs.imapAccount].value }, { it[ImapAccountFolderSyncs.folder] })

                // The same for the sign-ins the ones connected through a provider log in with.
                val grantsByAccount = if (accounts.isEmpty()) emptyMap() else OAuthGrants
                    .select(OAuthGrants.imapAccount, OAuthGrants.provider, OAuthGrants.requiresReauthentication)
                    .where { OAuthGrants.imapAccount inList accounts.map { it.id } }
                    .associateBy { it[OAuthGrants.imapAccount]!!.value }

                accounts.map { inbox ->
                    val grant = grantsByAccount[inbox.id]
                    inbox.copy(
                        folders = foldersByAccount[inbox.id].orEmpty(),
                        emailCount = mailsByAccount[inbox.id] ?: 0L,
                        oauthProvider = grant?.get(OAuthGrants.provider),
                        requiresReauthentication = grant?.get(OAuthGrants.requiresReauthentication) ?: false,
                    )
                }
            }

            call.respond(InboxesResponse(inboxes))
        }
    }
}

@Serializable
private data class InboxesResponse(
    @SerialName("inboxes") val inboxes: List<Inbox>,
) {
    @Serializable
    data class Inbox(
        @SerialName("id") val id: Uuid,
        @JsonSchema.Description("What the user calls it; null for one without a name, which is shown by its username")
        @SerialName("name") val name: String?,
        @SerialName("host") val host: String,
        @SerialName("port") val port: Int,
        @JsonSchema.Description("The IMAP login, for most providers the address itself")
        @SerialName("username") val username: String,
        @JsonSchema.Description("Whether its importer is switched off; nothing imported is affected by that")
        @SerialName("is_paused") val isPaused: Boolean,
        @JsonSchema.Description("`#rrggbb` in lower case; null for one without a colour")
        @SerialName("color") val color: String?,
        @JsonSchema.Description("The synced folders by name, alphabetically")
        @SerialName("folders") val folders: List<String>,
        @JsonSchema.Description("How many mails were imported through it, which deleting it deletes")
        @SerialName("email_count") val emailCount: Long,
        @JsonSchema.Description("The provider it was signed in to at, `google` or `microsoft`; null for one that logs in with a password")
        @SerialName("oauth_provider") val oauthProvider: String?,
        @JsonSchema.Description("Whether the provider refused its sign-in; it is not imported until the user signs in there again")
        @SerialName("requires_reauthentication") val requiresReauthentication: Boolean,
    )
}
