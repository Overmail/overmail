package es.jvbabi.overmail.domain.model

import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Which side of a mail a person is searched on. */
enum class PersonMode {
    /** The sender or a recipient. */
    Either,
    From,
    To,
}

/** A person a search is narrowed down to. */
data class PersonFilter(val participant: Participant, val mode: PersonMode)

/**
 * What is searched for: the words of [text], spread over a mail in any order, and what the mail has
 * to be besides -- from any of the senders, to or with every other person, and with every label.
 */
data class EmailSearch(
    val text: String = "",
    val people: List<PersonFilter> = emptyList(),
    val labels: List<Label> = emptyList(),
) {
    /** Whether there is anything to search for. */
    val isBlank: Boolean get() = text.isBlank() && people.isEmpty() && labels.isEmpty()
}

/** A text and the stretches of it that were searched for. */
data class HighlightedText(val text: String, val matches: List<IntRange> = emptyList())

/** A mail a search found, as much of it as a row shows. */
data class EmailSearchHit(
    val emailId: Uuid,
    /** Who sent it. The search does not say who that is in the address book, so the id is the mail's. */
    val sender: Participant,
    val senderName: HighlightedText,
    val subject: HighlightedText?,
    val sentAt: Instant,
    /** Where in the text the words were found, or how it begins; null for a mail without text. */
    val excerpt: HighlightedText?,
    /** The words it was found without, as they were typed. */
    val missing: List<String> = emptyList(),
)

/** What a search can be narrowed down to, going by what is typed. */
data class SearchSuggestions(
    val people: List<Participant> = emptyList(),
    /** How many of the last words typed the people were found by. */
    val peopleWords: Int = 0,
    val labels: List<Label> = emptyList(),
    val labelWords: Int = 0,
)
