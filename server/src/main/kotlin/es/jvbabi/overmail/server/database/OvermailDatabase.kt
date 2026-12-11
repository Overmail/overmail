package es.jvbabi.overmail.server.database

import es.jvbabi.overmail.server.database.models.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

private const val POSTGRES_DRIVER = "org.postgresql.Driver"

/**
 * The one way into the database. Everything that reads or writes runs inside [query]: the DAO
 * entities in `database/models` only work while a transaction is open, and a reference read
 * outside one throws.
 */
class OvermailDatabase(private val database: Database) {

    constructor(config: DatabaseConfig) : this(
        Database.connect(
            url = config.jdbcUrl,
            driver = POSTGRES_DRIVER,
            user = config.user,
            password = config.password,
        )
    )

    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; isLenient = true; prettyPrint = false }
    }

    suspend fun init() {
        query {
            SchemaUtils.create(Users)
            // create() leaves an existing table alone, so a column added later has to be added here.
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS password VARCHAR(255)")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_secret VARCHAR(64)")
            exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS email_otp_active BOOLEAN DEFAULT TRUE NOT NULL")
            SchemaUtils.create(ImapAccounts, ImapAccountFolderSyncs)
            SchemaUtils.create(ImapFolderCursors)
            SchemaUtils.create(ImapAccounts)
            exec("ALTER TABLE imap_accounts ADD COLUMN IF NOT EXISTS color INTEGER")
            SchemaUtils.create(OAuthGrants)
            exec("ALTER TABLE oauth_grants ADD COLUMN IF NOT EXISTS requires_reauthentication BOOLEAN DEFAULT FALSE NOT NULL")
            SchemaUtils.create(EmailAvatars)
            SchemaUtils.create(EmailUsers)
            SchemaUtils.create(Emails, Attachments)
            exec("ALTER TABLE attachments ADD COLUMN IF NOT EXISTS content_id VARCHAR(255)")
            exec("ALTER TABLE attachments ADD COLUMN IF NOT EXISTS is_embedded BOOLEAN")
            SchemaUtils.create(RemoteImages)
            SchemaUtils.create(EmailPreviews)
            SchemaUtils.create(EmailRecipients)
            SchemaUtils.create(EmailAiClassificationEvents)
            SchemaUtils.create(Labels, EmailLabels)
            SchemaUtils.create(Stacks, EmailStacks)
            SchemaUtils.create(EmailArchives)
            SchemaUtils.create(AiChats, AiChatMessages)
            SchemaUtils.create(Knowledges)
            SchemaUtils.create(Shares)
            SchemaUtils.create(Shares)
            SchemaUtils.create(Views)
            SchemaUtils.create(Sessions)
            SchemaUtils.create(ApiKeys)
        }
    }

    /**
     * Runs [block] in a transaction on [Dispatchers.IO]. The JDBC driver blocks the thread it is
     * called on, so this must not happen on the Netty event loop.
     */
    suspend fun <T> query(block: suspend JdbcTransaction.() -> T): T =
        withContext(Dispatchers.IO) { suspendTransaction(database) { block() } }
}
