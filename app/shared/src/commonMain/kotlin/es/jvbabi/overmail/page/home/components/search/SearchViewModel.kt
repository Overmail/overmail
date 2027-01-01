@file:OptIn(FlowPreview::class)

package es.jvbabi.overmail.page.home.components.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import es.jvbabi.overmail.domain.model.Email
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.EmailSearchHit
import es.jvbabi.overmail.domain.model.HighlightedText
import es.jvbabi.overmail.domain.model.Label
import es.jvbabi.overmail.domain.model.OvermailAccount
import es.jvbabi.overmail.domain.model.Participant
import es.jvbabi.overmail.domain.model.PersonFilter
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.domain.model.SearchSuggestions
import es.jvbabi.overmail.domain.model.ViewState
import es.jvbabi.overmail.domain.repository.EmailsRepository
import es.jvbabi.overmail.domain.repository.LabelsRepository
import es.jvbabi.overmail.domain.repository.ParticipantsRepository
import es.jvbabi.overmail.domain.repository.SearchRepository
import es.jvbabi.overmail.domain.repository.ViewResult
import es.jvbabi.overmail.domain.usecase.account.GetCurrentAccountUseCase
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

private val logger = Logger.withTag("SearchViewModel")

/** How long the typing has to pause before it is searched for, and before anything is suggested for it. */
private const val SEARCH_DEBOUNCE_MILLIS = 250L
private const val SUGGESTION_DEBOUNCE_MILLIS = 150L

/** One letter is the beginning of half the address book. */
private const val MIN_SUGGESTION_LETTERS = 2

/**
 * The search of the list: what is typed, the people and labels it is narrowed down to, and what the
 * server finds for it. Without the server it is the mails on the device that are searched, which
 * knows their subject and how they begin.
 */
class SearchViewModel(
    private val searchRepository: SearchRepository,
    private val emailsRepository: EmailsRepository,
    private val labelsRepository: LabelsRepository,
    private val participantsRepository: ParticipantsRepository,
    getCurrentAccountUseCase: GetCurrentAccountUseCase,
) : ViewModel() {
    val state: StateFlow<SearchState>
        field = MutableStateFlow(SearchState())

    /** Counted up to search again for what is there already. */
    private val attempt = MutableStateFlow(0)

    private val account: Flow<OvermailAccount?> = getCurrentAccountUseCase()

    init {
        viewModelScope.launch {
            combine(
                account,
                state.map { it.query }.distinctUntilChanged().debounce { if (it.isBlank()) 0 else SUGGESTION_DEBOUNCE_MILLIS },
                ::Pair,
            ).distinctUntilChanged().collectLatest { (account, typed) -> suggest(typed, account) }
        }

        viewModelScope.launch {
            combine(
                account,
                state.map { it.search }.distinctUntilChanged().debounce { if (it.text.isBlank()) 0 else SEARCH_DEBOUNCE_MILLIS },
                attempt,
                ::Triple,
            ).distinctUntilChanged().collectLatest { (account, search) ->
                if (account != null && !search.isBlank) search(search, account)
            }
        }
    }

    private suspend fun suggest(typed: String, account: OvermailAccount?) {
        val lastWord = typed.trim().substringAfterLast(' ')
        // What was suggested before stays until the next answer, or the row would blink with every key.
        val suggestions = when {
            account == null || lastWord.length in 1 until MIN_SUGGESTION_LETTERS -> SearchSuggestions()
            else -> searchRepository.suggest(typed, account).getOrElse { suggestLocally(lastWord, account) }
        }
        state.update { it.copy(suggestions = suggestions, suggestedFor = typed) }
    }

    private suspend fun suggestLocally(lastWord: String, account: OvermailAccount): SearchSuggestions {
        val words = if (lastWord.isEmpty()) 0 else 1
        return SearchSuggestions(
            people = participantsRepository.search(lastWord, instantLocalEmission = true, account).first().data.take(MAX_LOCAL_SUGGESTIONS),
            peopleWords = words,
            labels = labelsRepository.search(lastWord, instantLocalEmission = true, account).first().data.take(MAX_LOCAL_SUGGESTIONS),
            labelWords = words,
        )
    }

    private suspend fun search(search: EmailSearch, account: OvermailAccount) {
        val hits = searchRepository.search(search, account).getOrElse { e ->
            logger.w(e) { "The server did not answer the search, looking on the device" }
            val emails = emailsRepository.getView(localView(search), instantLocalEmission = true, user = account).first().results
                .filterIsInstance<ViewResult.Item>()
                .map { it.email }
                .filter { it.passes(search) }
            state.update { it.answered(search, SearchResults(emails.map { email -> email.toRow() }, isLocal = true)) }
            return
        }

        // The hits say all a row needs, so they are shown at once; the mails behind them add what
        // changes -- read or not, the labels -- and are on the device by the time one is opened.
        state.update { state ->
            state.answered(search, SearchResults(hits.map { SearchRow(it, emailsRepository.peekEmail(it.emailId)) }))
        }
        emailsRepository.getEmails(hits.map { it.emailId }, account).collect { emails ->
            val byId = emails.associateBy { it.id }
            state.update { state ->
                if (state.answeredSearch != search) return@update state
                state.copy(results = state.results?.let { results -> results.copy(rows = results.rows.map { it.copy(email = byId[it.hit.emailId] ?: it.email) }) })
            }
        }
    }

    fun onEvent(event: SearchEvent) {
        when (event) {
            is SearchEvent.SetQuery -> state.update { it.copy(query = event.query).withoutStaleResults() }

            SearchEvent.Reset -> state.update { it.copy(query = "", people = emptyList(), labels = emptyList()).withoutStaleResults() }

            SearchEvent.Retry -> {
                state.update { it.copy(answeredSearch = null) }
                attempt.update { it + 1 }
            }

            // What was typed to find them has done its job; the rest of the search stays.
            is SearchEvent.AddPerson -> state.update { state ->
                state.copy(
                    people = state.people.filterNot { it.participant.id == event.participant.id } + PersonFilter(event.participant, PersonMode.Either),
                    query = queryWithout(state.query, state.suggestedFor, state.suggestions.peopleWords),
                )
            }

            is SearchEvent.AddLabel -> state.update { state ->
                state.copy(
                    labels = state.labels.filterNot { it.id == event.label.id } + event.label,
                    query = queryWithout(state.query, state.suggestedFor, state.suggestions.labelWords),
                )
            }

            is SearchEvent.SetPersonMode -> state.update { state ->
                state.copy(people = state.people.map { if (it.participant.id == event.participantId) it.copy(mode = event.mode) else it })
            }

            is SearchEvent.RemovePerson -> state.update { state ->
                state.copy(people = state.people.filterNot { it.participant.id == event.participantId }).withoutStaleResults()
            }

            is SearchEvent.RemoveLabel -> state.update { state ->
                state.copy(labels = state.labels.filterNot { it.id == event.labelId }).withoutStaleResults()
            }
        }
    }

    private companion object {
        const val MAX_LOCAL_SUGGESTIONS = 6
    }
}

/** The mails on the device [search] may be about; the people and labels are looked at in [passes]. */
private fun localView(search: EmailSearch) = ViewState(
    filter = ViewState.MailboxWithArchive.filter.copy(query = search.text.trim().ifEmpty { null }),
)

/** The people and labels of [search], read the way the server reads them, see [EmailSearch]. */
internal fun Email.passes(search: EmailSearch): Boolean {
    val recipientIds = recipients.mapTo(HashSet()) { it.participant.id }
    val senders = search.people.filter { it.mode == PersonMode.From }
    return (senders.isEmpty() || senders.any { it.participant.id == sentBy.id }) &&
        search.people.all { (participant, mode) ->
            when (mode) {
                PersonMode.From -> true
                PersonMode.To -> participant.id in recipientIds
                PersonMode.Either -> participant.id == sentBy.id || participant.id in recipientIds
            }
        } &&
        search.labels.all { label -> labels.any { it.id == label.id } }
}

private fun Email.toRow() = SearchRow(
    hit = EmailSearchHit(
        emailId = id,
        sender = sentBy,
        senderName = HighlightedText(sentBy.displayName),
        subject = subject?.takeIf { it.isNotBlank() }?.let { HighlightedText(it) },
        sentAt = sentAt,
        excerpt = preview?.takeIf { it.isNotEmpty() }?.let { HighlightedText(it) },
    ),
    email = this,
)

/**
 * [query] without the last [words] of [suggestedFor], which a suggestion was found by. The query may
 * have gone on since: "ann" goes for somebody suggested for "an", but not what was typed behind it.
 * Nothing goes when it has become another text altogether.
 */
internal fun queryWithout(query: String, suggestedFor: String, words: Int): String {
    if (words == 0 || !query.startsWith(suggestedFor)) return query
    val starts = Regex("\\S+").findAll(suggestedFor).map { it.range.first }.toList()
    val start = starts.getOrNull(starts.size - words) ?: return query
    val goesOn = suggestedFor.lastOrNull()?.isWhitespace() == false
    val rest = query.drop(suggestedFor.length).let { if (goesOn) it.dropWhile { char -> !char.isWhitespace() } else it }
    val before = query.take(start).trimEnd()
    // A space behind what is left, to go on typing.
    return if (before.isEmpty()) rest.trimStart() else "$before ${rest.trimStart()}"
}

data class SearchState(
    val query: String = "",
    val people: List<PersonFilter> = emptyList(),
    val labels: List<Label> = emptyList(),

    val suggestions: SearchSuggestions = SearchSuggestions(),
    /** The query [suggestions] were found for. */
    val suggestedFor: String = "",

    /** What was found last, null before the first answer. Stays until the next one is there. */
    val results: SearchResults? = null,
    /** What [results] answer. */
    val answeredSearch: EmailSearch? = null,
) {
    val search: EmailSearch = EmailSearch(text = query.trim(), people = people, labels = labels)

    /** Whether there is a search at all, whose results take the place of the list. */
    val isActive: Boolean = !search.isBlank

    /** Whether what is shown is still about something typed before. */
    val isSearching: Boolean = isActive && answeredSearch != search

    /** What can still be added. */
    val suggestedPeople: List<Participant> = people.map { it.participant.id }.let { active -> suggestions.people.filterNot { it.id in active } }
    val suggestedLabels: List<Label> = labels.map { it.id }.let { active -> suggestions.labels.filterNot { it.id in active } }

    /** With what [search] found, unless the search was given up meanwhile. */
    internal fun answered(search: EmailSearch, results: SearchResults) =
        if (isActive) copy(results = results, answeredSearch = search) else this

    /** A search that is over has no results, and the next one starts without them. */
    internal fun withoutStaleResults() = if (isActive) this else copy(results = null, answeredSearch = null)
}

/** [isLocal] when the server did not answer and these are only the mails on the device. */
data class SearchResults(val rows: List<SearchRow>, val isLocal: Boolean = false)

/** A mail that was found, and once it is on the device the mail itself. */
data class SearchRow(val hit: EmailSearchHit, val email: Email?)

sealed class SearchEvent {
    data class SetQuery(val query: String) : SearchEvent()
    /** Back to no search at all: nothing typed, nothing picked. */
    data object Reset : SearchEvent()
    /** Asks the server again. */
    data object Retry : SearchEvent()
    data class AddPerson(val participant: Participant) : SearchEvent()
    data class SetPersonMode(val participantId: Uuid, val mode: PersonMode) : SearchEvent()
    data class RemovePerson(val participantId: Uuid) : SearchEvent()
    data class AddLabel(val label: Label) : SearchEvent()
    data class RemoveLabel(val labelId: Uuid) : SearchEvent()
}
