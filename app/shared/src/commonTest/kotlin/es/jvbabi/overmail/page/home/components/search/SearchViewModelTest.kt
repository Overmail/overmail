@file:OptIn(ExperimentalCoroutinesApi::class)

package es.jvbabi.overmail.page.home.components.search

import es.jvbabi.overmail.domain.model.ArchivedState
import es.jvbabi.overmail.domain.model.Attachment
import es.jvbabi.overmail.domain.model.CacheableResource
import es.jvbabi.overmail.domain.model.Email
import es.jvbabi.overmail.domain.model.EmailBody
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.EmailSearchHit
import es.jvbabi.overmail.domain.model.HighlightedText
import es.jvbabi.overmail.domain.model.Label
import es.jvbabi.overmail.domain.model.LabelReference
import es.jvbabi.overmail.domain.model.NetworkErrorKind
import es.jvbabi.overmail.domain.model.NetworkException
import es.jvbabi.overmail.domain.model.OvermailAccount
import es.jvbabi.overmail.domain.model.Participant
import es.jvbabi.overmail.domain.model.PersonFilter
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.domain.model.SearchSuggestions
import es.jvbabi.overmail.domain.model.ViewState
import es.jvbabi.overmail.domain.repository.AccountRepository
import es.jvbabi.overmail.domain.repository.EmailsRepository
import es.jvbabi.overmail.domain.repository.FetchPolicy
import es.jvbabi.overmail.domain.repository.Key
import es.jvbabi.overmail.domain.repository.KeyValueRepository
import es.jvbabi.overmail.domain.repository.LabelsRepository
import es.jvbabi.overmail.domain.repository.ParticipantsRepository
import es.jvbabi.overmail.domain.repository.RedeemAuthCodeResponse
import es.jvbabi.overmail.domain.repository.SearchRepository
import es.jvbabi.overmail.domain.repository.UserinfoResponse
import es.jvbabi.overmail.domain.repository.ViewResult
import es.jvbabi.overmail.domain.repository.ViewSnapshot
import es.jvbabi.overmail.domain.usecase.account.GetCurrentAccountUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okio.BufferedSink
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class SearchViewModelTest {
    private val server = FakeSearch()
    private val device = FakeEmails()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = SearchViewModel(
        searchRepository = server,
        emailsRepository = device,
        labelsRepository = FakeLabels,
        participantsRepository = FakeParticipants,
        getCurrentAccountUseCase = GetCurrentAccountUseCase(FakeAccounts, FakeKeyValues),
    )

    private val SearchViewModel.rows get() = state.value.results?.rows.orEmpty().map { it.hit.emailId }

    @Test
    fun theBestMatchesComeInTheServersOrderAndTheMailsBehindThemFollow() = runTest {
        server.hits = listOf(hit(2), hit(1))
        device.stored.value = listOf(email(1))
        val viewModel = viewModel()
        viewModel.onEvent(SearchEvent.SetQuery("plan"))
        assertTrue(viewModel.state.value.isSearching)
        advanceUntilIdle()

        assertEquals(listOf(email(2).id, email(1).id), viewModel.rows)
        assertFalse(viewModel.state.value.isSearching)
        // The one that is not on the device yet is shown all the same.
        assertEquals(listOf(null, email(1)), viewModel.state.value.results?.rows?.map { it.email })
        device.stored.value = listOf(email(1), email(2))
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.results?.rows?.first()?.email)
    }

    @Test
    fun onlyWhatIsLeftAfterTypingIsSearchedFor() = runTest {
        val viewModel = viewModel()
        listOf("p", "pl", "pla", "plan").forEach { viewModel.onEvent(SearchEvent.SetQuery(it)) }
        advanceUntilIdle()
        assertEquals(listOf("plan"), server.searches.map { it.text })
        // A space behind it is the same search.
        viewModel.onEvent(SearchEvent.SetQuery("plan "))
        advanceUntilIdle()
        assertEquals(1, server.searches.size)
    }

    @Test
    fun resultsStayUntilTheNextOnesAreThereAndGoWithTheSearch() = runTest {
        server.hits = listOf(hit(1))
        val viewModel = viewModel()
        viewModel.onEvent(SearchEvent.SetQuery("plan"))
        advanceUntilIdle()

        server.hold = CompletableDeferred()
        viewModel.onEvent(SearchEvent.SetQuery("plans"))
        advanceUntilIdle()
        assertEquals(listOf(email(1).id), viewModel.rows)
        assertTrue(viewModel.state.value.isSearching)

        // Given up while it is under way: its answer is nobody's any more.
        viewModel.onEvent(SearchEvent.Reset)
        server.hold?.complete(Unit)
        advanceUntilIdle()
        assertNull(viewModel.state.value.results)
        assertFalse(viewModel.state.value.isActive)
    }

    @Test
    fun aPersonTakesThePlaceOfTheWordsTheyWereFoundBy() = runTest {
        server.suggestions = SearchSuggestions(people = listOf(ANNA, BEN), peopleWords = 1)
        val viewModel = viewModel()
        viewModel.onEvent(SearchEvent.SetQuery("plan ann"))
        advanceUntilIdle()
        viewModel.onEvent(SearchEvent.AddPerson(ANNA))
        advanceUntilIdle()

        assertEquals("plan ", viewModel.state.value.query)
        assertEquals(EmailSearch("plan", listOf(PersonFilter(ANNA, PersonMode.Either))), server.searches.last())
        assertEquals(listOf(BEN), viewModel.state.value.suggestedPeople)

        viewModel.onEvent(SearchEvent.SetPersonMode(ANNA.id, PersonMode.To))
        advanceUntilIdle()
        assertEquals(listOf(PersonFilter(ANNA, PersonMode.To)), server.searches.last().people)
    }

    @Test
    fun aSingleLetterSuggestsNothingAndNothingTypedTheMostFrequent() = runTest {
        server.suggestions = SearchSuggestions(people = listOf(ANNA))
        val viewModel = viewModel()
        advanceUntilIdle()
        assertEquals(listOf(ANNA), viewModel.state.value.suggestedPeople)
        viewModel.onEvent(SearchEvent.SetQuery("a"))
        advanceUntilIdle()
        assertEquals(emptyList(), viewModel.state.value.suggestedPeople)
    }

    @Test
    fun withoutTheServerTheDeviceIsSearchedAndRetryingAsksAgain() = runTest {
        server.isReachable = false
        device.view = listOf(email(1, from = ANNA), email(2, from = BEN))
        val viewModel = viewModel()
        viewModel.onEvent(SearchEvent.SetQuery("mail"))
        viewModel.onEvent(SearchEvent.AddPerson(BEN))
        viewModel.onEvent(SearchEvent.SetQuery("mail"))
        advanceUntilIdle()

        assertTrue(viewModel.state.value.results!!.isLocal)
        assertEquals(listOf(email(2).id), viewModel.rows)
        assertEquals("mail", device.viewed?.filter?.query)

        server.isReachable = true
        server.hits = listOf(hit(3))
        viewModel.onEvent(SearchEvent.Retry)
        assertTrue(viewModel.state.value.isSearching)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.results!!.isLocal)
        assertEquals(listOf(email(3).id), viewModel.rows)
    }

    private fun hit(number: Long) = EmailSearchHit(
        emailId = email(number).id,
        sender = ANNA,
        senderName = HighlightedText("Anna"),
        subject = null,
        sentAt = email(number).sentAt,
        excerpt = null,
    )
}

private class FakeSearch : SearchRepository {
    var hits: List<EmailSearchHit> = emptyList()
    var suggestions = SearchSuggestions()
    var isReachable = true
    /** An answer waits for it. */
    var hold: CompletableDeferred<Unit>? = null
    val searches = mutableListOf<EmailSearch>()

    private val unreachable get() = NetworkException(NetworkErrorKind.ConnectionError)

    override suspend fun search(search: EmailSearch, user: OvermailAccount): Result<List<EmailSearchHit>> {
        searches += search
        hold?.await()
        return if (isReachable) Result.success(hits) else Result.failure(unreachable)
    }

    override suspend fun suggest(typed: String, user: OvermailAccount): Result<SearchSuggestions> =
        if (isReachable) Result.success(suggestions) else Result.failure(unreachable)
}

private class FakeEmails : EmailsRepository {
    val stored = MutableStateFlow<List<Email>>(emptyList())
    var view: List<Email> = emptyList()
    var viewed: ViewState? = null

    override fun getView(viewSettingsState: ViewState, instantLocalEmission: Boolean, user: OvermailAccount): Flow<ViewSnapshot> {
        viewed = viewSettingsState
        return flowOf(ViewSnapshot(view.map { ViewResult.Item(it) }, isSettled = false))
    }

    override fun getEmails(emailIds: List<Uuid>, user: OvermailAccount, policy: FetchPolicy): Flow<List<Email>> = stored
    override fun peekEmail(emailId: Uuid): Email? = null

    override fun getEmail(emailId: Uuid, user: OvermailAccount, policy: FetchPolicy): Flow<Email?> = TODO()
    override suspend fun getBody(emailId: Uuid, user: OvermailAccount): Result<EmailBody> = TODO()
    override suspend fun downloadAttachment(attachment: Attachment, user: OvermailAccount, sink: BufferedSink, onProgress: (Float) -> Unit): Result<Unit> = TODO()
    override fun peekBody(emailId: Uuid): EmailBody? = TODO()
    override suspend fun setArchivedState(email: Email, archivedState: ArchivedState, user: OvermailAccount): Result<Unit> = TODO()
    override suspend fun setRead(email: Email, isRead: Boolean, user: OvermailAccount): Result<Unit> = TODO()
}

private object FakeLabels : LabelsRepository {
    override fun search(query: String, instantLocalEmission: Boolean, overmailAccount: OvermailAccount): Flow<CacheableResource<List<Label>>> =
        flowOf(CacheableResource(listOf(UNI), CacheableResource.Source.Cache))
    override fun getByIds(ids: List<Uuid>, overmailAccount: OvermailAccount): Flow<List<Label>> = TODO()
    override suspend fun lookUp(ids: List<Uuid>, overmailAccount: OvermailAccount): Result<List<LabelReference>> = TODO()
}

private object FakeParticipants : ParticipantsRepository {
    override fun search(query: String, instantLocalEmission: Boolean, overmailAccount: OvermailAccount): Flow<CacheableResource<List<Participant>>> =
        flowOf(CacheableResource(listOf(BEN), CacheableResource.Source.Cache))
    override fun getByIds(ids: List<Uuid>, overmailAccount: OvermailAccount): Flow<List<Participant>> = TODO()
    override suspend fun lookUp(ids: List<Uuid>, overmailAccount: OvermailAccount): Result<List<Participant>> = TODO()
}

private object FakeAccounts : AccountRepository {
    override fun getById(id: Uuid): Flow<OvermailAccount?> = flowOf(ACCOUNT)
    override fun getAccounts(): Flow<List<OvermailAccount>> = flowOf(listOf(ACCOUNT))

    override suspend fun setPushToken(account: OvermailAccount, pushToken: String): Result<Unit> = TODO()
    override suspend fun saveAccount(account: OvermailAccount) = TODO()
    override suspend fun redeemAuthCode(homeserver: String, code: String): Result<RedeemAuthCodeResponse> = TODO()
    override suspend fun getUserInfo(homeserver: String, token: String): Result<UserinfoResponse> = TODO()
}

private object FakeKeyValues : KeyValueRepository {
    @Suppress("UNCHECKED_CAST")
    override fun <T> get(key: Key<T>): Flow<T?> = flowOf(ACCOUNT.id as T)
    override suspend fun <T> set(key: Key<T>, value: T) = TODO()
    override suspend fun <T> delete(key: Key<T>) = TODO()
}
