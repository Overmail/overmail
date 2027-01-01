package es.jvbabi.overmail.server.database.models

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/**
 * What the search reads instead of the mail: its texts folded into words, see `data/search/`.
 * `EmailSearchIndexer` is what fills it.
 *
 * No entity, like [EmailPreviews]: the key is the mail, and every access is a join or an upsert.
 */
object EmailSearchEntries : Table("email_search_entries") {
    val email = reference("email_id", Emails, onDelete = ReferenceOption.CASCADE)

    val subject = text("subject")

    /** Name and address of the sender. */
    val sender = text("sender")

    /** Names and addresses of the recipients, and what the attachments are called. */
    val details = text("details")

    /** Year and month it was sent in, so "invoice december 2026" finds a mail that says neither. */
    val sentWords = text("sent_words")

    /**
     * All of the above and the body. What a search asks the database for is asked of this column
     * alone, so one trigram index serves every field, see `OvermailDatabase.init`.
     */
    val content = text("content")

    /** Which reading of a mail wrote the row; an older one is written again at startup. */
    val version = integer("version").index()

    override val primaryKey = PrimaryKey(email)
}

/**
 * Every word in the mails of a user, which is what a typo is corrected with: the words close to
 * what was typed are looked up here and then searched for. Words outlive the mails they came
 * from, which costs nothing but a search that finds nothing.
 */
object EmailSearchWords : Table("email_search_words") {
    val user = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val word = varchar("word", 40)

    override val primaryKey = PrimaryKey(user, word)
}
