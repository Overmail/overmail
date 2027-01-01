package es.jvbabi.overmail.server.http.email.search

import es.jvbabi.overmail.server.data.search.EmailSearchIndexer
import es.jvbabi.overmail.server.database.OvermailDatabase
import es.jvbabi.overmail.server.database.models.Email
import es.jvbabi.overmail.server.database.models.EmailArchive
import es.jvbabi.overmail.server.database.models.EmailArchiveAction
import es.jvbabi.overmail.server.database.models.EmailSearchEntries
import es.jvbabi.overmail.server.database.models.EmailUser
import es.jvbabi.overmail.server.database.models.ImapAccount
import es.jvbabi.overmail.server.database.models.User
import es.jvbabi.overmail.server.http.api.installApiErrorHandling
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.AuthenticationContext
import io.ktor.server.auth.AuthenticationProvider
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Which mails a search finds and in which order, through the route and on rows the indexer wrote. */
class EmailSearchTest {

    private val database = OvermailDatabase(
        Database.connect("jdbc:h2:mem:email-search-${Uuid.random()};MODE=MYSQL;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
    )

    private lateinit var signedIn: User

    @Test
    fun `the words may be spread over subject, sender, text and date`() = testApplication {
        setUp()
        val wanted = addMail("Ihre Abrechnung", sender = "Notion Team", text = "Danke für die Zahlung.", sent = "2026-03-04T10:00:00Z")
        addMail("Ihre Abrechnung", sender = "Notion Team", sent = "2025-03-04T10:00:00Z")
        addMail("Urlaubsfotos", sender = "Oma", sent = "2026-03-04T10:00:00Z")

        val found = search("abrechnung 2026 notion team")

        assertEquals(wanted, found.first().id())
        assertEquals(emptyList(), found.first().missing())
        // Last year's lacks one word, and says which.
        assertEquals(listOf(listOf("2026")), found.drop(1).map { it.missing() })
    }

    @Test
    fun `a mail that has only html is found by its text`() = testApplication {
        setUp()
        val wanted = addMail("Hallo", html = "<p>Ihre <b>Strom</b>rechnung liegt bei</p>")

        val found = search("rechnung")
        assertEquals(listOf(wanted), found.map { it.id() })
        assertEquals("Ihre Stromrechnung liegt bei", found.single()["excerpt"]!!.jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a typo finds what was meant`() = testApplication {
        setUp()
        val wanted = addMail("Deine Rechnung von Apple")
        addMail("Urlaubsfotos")

        assertEquals(listOf(wanted), search("rechnugn aple").map { it.id() })
    }

    @Test
    fun `a word that several mails have is not taken for a typo`() = testApplication {
        setUp()
        val logins = List(3) { addMail("Login $it") }
        addMail("Logic")

        assertEquals(logins.toSet(), search("login").map { it.id() }.toSet())
    }

    @Test
    fun `the subject counts for more than the text, and what was typed for more than a correction`() = testApplication {
        setUp()
        val inText = addMail("Hallo", text = "Ein Wort zur Rechnung")
        val inSubject = addMail("Rechnung")
        assertEquals(listOf(inSubject, inText), search("rechnung").map { it.id() })

        val asTyped = addMail("Hallo", text = "Die Rechung, so geschrieben")
        assertEquals(asTyped, search("rechung").first().id())
    }

    @Test
    fun `nobody finds the mail of somebody else, or spam`() = testApplication {
        setUp()
        addMail("Rechnung eins")
        val spam = addMail("Rechnung zwei")
        database.query {
            EmailArchive.new {
                email = Email.findById(spam)!!
                action = EmailArchiveAction.Spam
                createdByAgent = false
                createdAt = Instant.parse("2026-06-01T00:00:00Z")
            }
        }
        assertEquals(1, search("rechnung").size)

        setUp(installed = true)
        assertEquals(0, search("rechnung").size)
        assertEquals(0, search("rechnugn").size)
    }

    @Test
    fun `nothing typed is the newest mails, and only signs are nothing found`() = testApplication {
        setUp()
        val older = addMail("Eins", sent = "2026-01-01T00:00:00Z")
        val newer = addMail("Zwei", sent = "2026-02-01T00:00:00Z")

        assertEquals(listOf(newer, older), search("").map { it.id() })
        assertEquals(listOf(newer), search("", limit = "1").map { it.id() })
        assertEquals(0, search("%_'").size)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/emails/search?limit=x").status)
    }

    @Test
    fun `the backfill reaches mails without an entry and those of an older version`() = testApplication {
        setUp()
        val old = addMail("Alt")
        addMail("Neu", indexed = false)
        database.query {
            EmailSearchEntries.update({ EmailSearchEntries.email eq old }) {
                it[content] = " "
                it[version] = 0
            }
        }

        EmailSearchIndexer(database).backfill()

        assertEquals(2, database.query { EmailSearchEntries.selectAll().count() })
        assertEquals(listOf(old), search("alt").map { it.id() })
    }

    private suspend fun ApplicationTestBuilder.search(query: String, limit: String? = null): List<JsonObject> {
        val response = client.get("/api/emails/search") {
            parameter("query", query)
            if (limit != null) parameter("limit", limit)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject["emails"]!!.jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.id() = Uuid.parse(this["id"]!!.jsonPrimitive.content)
    private fun JsonObject.missing() = this["missing"]!!.jsonArray.map { it.jsonPrimitive.content }

    private suspend fun addMail(
        subject: String,
        sender: String = "The Sender",
        text: String? = null,
        html: String? = null,
        sent: String = "2026-05-01T10:00:00Z",
        indexed: Boolean = true,
    ): Uuid {
        val id = database.query {
            Email.new {
                imapAccount = ImapAccount.all().first { it.user.id == signedIn.id }
                this.sender = EmailUser.all().first { it.user.id == signedIn.id }
                senderName = sender
                this.subject = subject
                this.sent = Instant.parse(sent)
                rawContent = ByteArray(0)
                textContent = text
                htmlContent = html
            }.id.value
        }
        if (indexed) EmailSearchIndexer(database).index(id)
        return id
    }

    /** A new user with a mailbox, who is the one signed in from here on. */
    private suspend fun ApplicationTestBuilder.setUp(installed: Boolean = false) {
        database.init()
        database.query {
            signedIn = User.new {
                username = "owner-${Uuid.random()}"
                email = "owner-${Uuid.random()}@example.com"
                firstname = "Julius"
                lastname = "Babies"
            }
            ImapAccount.new {
                user = signedIn
                host = "imap.example.com"
                port = 993
                username = "owner"
                password = "secret"
            }
            EmailUser.new {
                user = signedIn
                address = "sender@example.com"
            }
        }
        if (!installed) application {
            install(ContentNegotiation) { json() }
            installApiErrorHandling()
            install(Authentication) { alwaysSignedIn() }
            install(Koin) { modules(module { single<OvermailDatabase> { database } }) }
            routing { route("/api/emails/search") { emailSearch() } }
        }
    }

    private fun AuthenticationConfig.alwaysSignedIn() =
        register(object : AuthenticationProvider(TestConfig()) {
            override suspend fun onAuthenticate(context: AuthenticationContext) {
                context.principal(signedIn)
            }
        })

    private class TestConfig : AuthenticationProvider.Config(null)
}
