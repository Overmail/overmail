package es.jvbabi.overmail.page.home.components.search

import androidx.compose.ui.graphics.Color
import es.jvbabi.overmail.domain.model.ArchivedState
import es.jvbabi.overmail.domain.model.Email
import es.jvbabi.overmail.domain.model.EmailRecipient
import es.jvbabi.overmail.domain.model.EmailRecipientType
import es.jvbabi.overmail.domain.model.ImapAccount
import es.jvbabi.overmail.domain.model.Label
import es.jvbabi.overmail.domain.model.OvermailAccount
import es.jvbabi.overmail.domain.model.Participant
import kotlin.time.Instant
import kotlin.uuid.Uuid

internal val ACCOUNT = OvermailAccount(
    id = Uuid.fromLongs(0, 1),
    username = "owner",
    firstName = "Test",
    lastName = "User",
    email = "owner@example.com",
    homeserver = "https://overmail.example",
    token = "token",
)

internal fun person(number: Long, name: String) = Participant(
    id = Uuid.fromLongs(1, number),
    name = name,
    email = "${name.lowercase()}@example.com",
    avatarUrl = null,
    avatarPadding = null,
    emailCount = 1,
    overmailAccount = ACCOUNT,
)

internal val ANNA = person(1, "Anna")
internal val BEN = person(2, "Ben")
internal val CLEO = person(3, "Cleo")

internal val UNI = Label(Uuid.fromLongs(2, 1), "Uni", Color.Red, 1, ACCOUNT)
internal val BILLS = Label(Uuid.fromLongs(2, 2), "Rechnungen", Color.Blue, 1, ACCOUNT)

internal fun email(
    number: Long,
    from: Participant = ANNA,
    to: List<Participant> = emptyList(),
    labels: List<Label> = emptyList(),
) = Email(
    id = Uuid.fromLongs(3, number),
    overmailAccount = ACCOUNT,
    imapAccount = ImapAccount(Uuid.fromLongs(4, 1), null, "imap.example.com", 993, "owner", false, 0, ACCOUNT),
    sentBy = from,
    sentAt = Instant.fromEpochSeconds(1_800_000_000 - number),
    subject = "Mail $number",
    preview = "Wie sie beginnt",
    hasText = true,
    hasHtml = false,
    isRead = false,
    archivedState = ArchivedState.Unarchive,
    labels = labels,
    recipients = to.map { EmailRecipient(it, EmailRecipientType.Recipient) },
    attachments = emptyList(),
)
