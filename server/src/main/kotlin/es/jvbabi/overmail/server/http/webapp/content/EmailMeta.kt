package es.jvbabi.overmail.server.http.webapp.content

import es.jvbabi.overmail.server.database.models.Attachments
import es.jvbabi.overmail.server.database.models.EmailArchiveAction
import es.jvbabi.overmail.server.database.models.EmailArchives
import es.jvbabi.overmail.server.database.models.EmailAvatars
import es.jvbabi.overmail.server.database.models.EmailLabels
import es.jvbabi.overmail.server.database.models.EmailPreviews
import es.jvbabi.overmail.server.database.models.EmailRecipientType
import es.jvbabi.overmail.server.database.models.EmailRecipients
import es.jvbabi.overmail.server.database.models.EmailUsers
import es.jvbabi.overmail.server.database.models.Emails
import es.jvbabi.overmail.server.database.models.ImapAccounts
import es.jvbabi.overmail.server.database.models.Labels
import es.jvbabi.overmail.server.database.models.User
import es.jvbabi.overmail.server.http.avatar.avatarPadding
import es.jvbabi.overmail.server.http.avatar.avatarUrlOrNull
import es.jvbabi.overmail.server.http.users.me.inboxes.item.inboxColorHex
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import io.ktor.openapi.JsonSchema
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/**
 * Everything a screen shows of a mail without opening it: what a stack card, a table row and a
 * chip are all drawn from. The body is not in here -- that is `GET /api/emails/{id}/body`.
 *
 * One shape for the snapshot and for every update afterwards, so a client merges what arrives
 * over what it had instead of telling the two apart.
 */
@Serializable
data class EmailMeta(
    @SerialName("id") val id: Uuid,
    /** The mailbox it was imported through. */
    @SerialName("imap_account_id") val imapAccountId: Uuid,
    /** The colour that mailbox is marked with, `#rrggbb`; null for one without. */
    @SerialName("imap_account_color") val imapAccountColor: String? = null,
    @SerialName("subject") val subject: String?,
    /** Unix seconds. */
    @SerialName("sent") val sent: Long,
    @SerialName("is_read") val isRead: Boolean,
    /**
     * How the body begins, as one line. Null for a mail whose body nothing has looked at yet;
     * empty for one with nothing readable in it.
     */
    @SerialName("preview") val preview: String?,
    /** Whether the body has a plain text part, so a client knows what `/body` will answer before asking. */
    @SerialName("has_text") val hasText: Boolean,
    /** Whether the body has an html part. */
    @SerialName("has_html") val hasHtml: Boolean,
    /**
     * `unarchive`, `archive` or `spam` -- the latest event of the archive log. It travels with
     * the mail so a listing can drop a row that left the mailbox without asking what its window
     * holds any more.
     */
    @SerialName("archive_state") val archiveState: String,
    @SerialName("sender") val sender: Participant,
    @SerialName("to") val to: List<Participant>,
    @SerialName("cc") val cc: List<Participant>,
    @SerialName("bcc") val bcc: List<Participant>,
    @SerialName("labels") val labels: List<Label>,
    @JsonSchema.Description("Without the images the html body shows, which come with the body")
    @SerialName("attachments") val attachments: List<Attachment>,
) {
    /** Somebody a mail is from or to, as the address book has them. */
    @Serializable
    data class Participant(
        @SerialName("id") val id: Uuid,
        /** Display name from this mail's header, absent for a bare address. */
        @SerialName("name") val name: String?,
        @SerialName("address") val address: String,
        /** Null while no picture has been found for the address; the client shows initials then. */
        @SerialName("avatar_url") val avatarUrl: String?,
        /** How much of its box the picture gives up to fit a circle; null when none. */
        @SerialName("avatar_padding") val avatarPadding: Double?,
    )

    @Serializable
    data class Label(
        @SerialName("id") val id: Uuid,
        @SerialName("name") val name: String,
        @SerialName("color") val color: String,
        @SerialName("description") val description: String?,
        /** Why the agent attached it, when it was the agent. */
        @SerialName("assignment_reason") val assignmentReason: String?,
        @SerialName("created_by_agent") val createdByAgent: Boolean,
    )

    @Serializable
    data class Attachment(
        @SerialName("id") val id: Uuid,
        @SerialName("name") val name: String,
        @SerialName("size") val size: Long,
        @SerialName("content_type") val contentType: String,
    )
}

/**
 * The metadata of [ids] that belong to [userId], in no particular order.
 *
 * An id that does not exist or is somebody else's is simply missing from the answer -- the caller
 * cannot tell the two apart, and neither can the client.
 *
 * A query per one-to-many rather than one big join: labels, recipients and the archive log all
 * multiply a mail's row, and joined together they would hand every subject over once per
 * combination of the three.
 *
 * Has to run inside a transaction.
 */
fun loadEmailMeta(userId: User.Id, ids: Collection<Uuid>): List<EmailMeta> {
    if (ids.isEmpty()) return emptyList()

    val wanted = ids.distinct()

    val labelsByEmail = (EmailLabels innerJoin Labels)
        .select(
            EmailLabels.email,
            EmailLabels.reason,
            Labels.id,
            Labels.name,
            Labels.color,
            Labels.description,
            Labels.createdByAgent,
        )
        .where { EmailLabels.email inList wanted }
        .toList()
        .groupBy({ row -> row[EmailLabels.email].value }) { row ->
            EmailMeta.Label(
                id = row[Labels.id].value,
                name = row[Labels.name],
                color = row[Labels.color],
                description = row[Labels.description],
                assignmentReason = row[EmailLabels.reason],
                createdByAgent = row[Labels.createdByAgent],
            )
        }

    val recipientsByEmail = (EmailRecipients innerJoin EmailUsers leftJoin EmailAvatars)
        .select(
            EmailRecipients.email,
            EmailRecipients.name,
            EmailRecipients.type,
            EmailUsers.id,
            EmailUsers.address,
            EmailUsers.avatar,
            EmailAvatars.circlePadding,
        )
        .where { EmailRecipients.email inList wanted }
        .toList()
        .groupBy { row -> row[EmailRecipients.email].value }

    val attachmentsByMail = Attachments
        .select(Attachments.email, Attachments.id, Attachments.filename, Attachments.size, Attachments.contentType)
        // The images the html body shows are part of it, see `util/EmbeddedImages.kt`.
        .where { (Attachments.email inList wanted) and Attachments.contentId.isNull() }
        .toList()
        .groupBy({ row -> row[Attachments.email].value }) { row ->
            EmailMeta.Attachment(
                id = row[Attachments.id].value,
                name = row[Attachments.filename],
                size = row[Attachments.size],
                contentType = row[Attachments.contentType],
            )
        }

    // Read in order and collected into a map, so the last event of a mail is the one that stays:
    // the archive table is a log, and only its latest row says where the mail is now.
    val archiveByEmail = EmailArchives
        .select(EmailArchives.email, EmailArchives.action, EmailArchives.createdAt)
        .where { EmailArchives.email inList wanted }
        .orderBy(EmailArchives.createdAt, SortOrder.ASC)
        .associate { row -> row[EmailArchives.email].value to row[EmailArchives.action] }

    // Whether the parts are there, not the parts: the bodies are what makes a mail row heavy.
    val hasText = Emails.textContent.isNotNull()
    val hasHtml = Emails.htmlContent.isNotNull()

    // Columns, not the entity: loading an Email reads its raw source with it.
    return Emails
        .join(ImapAccounts, JoinType.INNER, Emails.imapAccount, ImapAccounts.id)
        .join(EmailUsers, JoinType.INNER, Emails.sender, EmailUsers.id)
        .join(EmailPreviews, JoinType.LEFT, Emails.id, EmailPreviews.email)
        .leftJoin(EmailAvatars)
        .select(
            Emails.id,
            Emails.imapAccount,
            ImapAccounts.color,
            Emails.subject,
            Emails.senderName,
            Emails.sent,
            Emails.isRead,
            EmailPreviews.preview,
            hasText,
            hasHtml,
            EmailUsers.id,
            EmailUsers.address,
            EmailUsers.avatar,
            EmailAvatars.circlePadding,
        )
        .where { (Emails.id inList wanted) and (ImapAccounts.user eq userId) }
        .map { row ->
            val id = row[Emails.id].value
            val recipients = recipientsByEmail[id] ?: emptyList()

            fun participants(type: EmailRecipientType) = recipients
                .filter { recipient -> recipient[EmailRecipients.type] == type }
                .map { recipient ->
                    EmailMeta.Participant(
                        id = recipient[EmailUsers.id].value,
                        name = recipient[EmailRecipients.name],
                        address = recipient[EmailUsers.address],
                        avatarUrl = recipient.avatarUrlOrNull(),
                        avatarPadding = recipient.avatarPadding(),
                    )
                }

            EmailMeta(
                id = id,
                imapAccountId = row[Emails.imapAccount].value,
                imapAccountColor = row[ImapAccounts.color]?.let(::inboxColorHex),
                subject = row[Emails.subject],
                sent = row[Emails.sent].epochSeconds,
                isRead = row[Emails.isRead],
                preview = row[EmailPreviews.preview],
                hasText = row[hasText],
                hasHtml = row[hasHtml],
                archiveState = (archiveByEmail[id] ?: EmailArchiveAction.Unarchive).wire(),
                sender = EmailMeta.Participant(
                    id = row[EmailUsers.id].value,
                    name = row[Emails.senderName],
                    address = row[EmailUsers.address],
                    avatarUrl = row.avatarUrlOrNull(),
                    avatarPadding = row.avatarPadding(),
                ),
                attachments = attachmentsByMail[id] ?: emptyList(),
                to = participants(EmailRecipientType.RECIPIENT),
                cc = participants(EmailRecipientType.CC),
                bcc = participants(EmailRecipientType.BCC),
                labels = (labelsByEmail[id] ?: emptyList()).distinctBy { it.id },
            )
        }
}

/** Spelled out here rather than by serializing the enum, which would put Kotlin names on the wire. */
private fun EmailArchiveAction.wire(): String = when (this) {
    EmailArchiveAction.Archive -> "archive"
    EmailArchiveAction.Unarchive -> "unarchive"
    EmailArchiveAction.Spam -> "spam"
}
