package es.jvbabi.overmail.server.database.models

import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.UuidTable
import org.jetbrains.exposed.v1.dao.UuidEntity
import org.jetbrains.exposed.v1.dao.UuidEntityClass
import kotlin.uuid.Uuid

object ImapAccounts : UuidTable("imap_accounts") {
    val user = reference("user_id", Users)

    /**
     * What the user calls it. Null for one nobody named, which is shown by its [username] -- so
     * a client falls back, and nothing here makes a name up.
     */
    val name = varchar("name", NAME_MAX_LENGTH).nullable()
    val host = varchar("host", 255)
    val port = integer("port")
    val username = varchar("username", 255)
    /**
     * Empty for an inbox signed in to at a provider: that one logs in with the bearer of its
     * `OAuthGrants` row instead.
     */
    val password = varchar("password", 255)

    /**
     * Whether the importer for this account is meant to be off.
     *
     * Paused rather than deleted is the whole point of it: nothing imported so far is touched, the
     * connection just stops being polled and watched. See `ImporterManager`.
     */
    val isPaused = bool("is_paused").default(false)

    /**
     * The colour the user marks this inbox with, as RGB (`0xRRGGBB`, no alpha). Null for one
     * without, which a client draws in its own default -- nothing here picks one.
     */
    val color = integer("color").nullable()

    const val NAME_MAX_LENGTH = 255
}

class ImapAccount(id: EntityID<Uuid>) : UuidEntity(id) {
    companion object : UuidEntityClass<ImapAccount>(ImapAccounts)

    var user by User referencedOn ImapAccounts.user
    var name by ImapAccounts.name
    var host by ImapAccounts.host
    var port by ImapAccounts.port
    var username by ImapAccounts.username
    var password by ImapAccounts.password
    var isPaused by ImapAccounts.isPaused
    var color by ImapAccounts.color

    val folderSyncs by ImapAccountFolderSync referrersOn ImapAccountFolderSyncs.imapAccount
}
