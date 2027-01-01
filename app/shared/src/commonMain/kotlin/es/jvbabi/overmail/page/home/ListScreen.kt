package es.jvbabi.overmail.page.home

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import es.jvbabi.overmail.domain.model.AiPrompt
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.domain.model.ViewState
import es.jvbabi.overmail.domain.repository.ViewResult
import es.jvbabi.overmail.page.LocalBottomNavBarHeight
import es.jvbabi.overmail.page.home.components.HEADER_HEIGHT
import es.jvbabi.overmail.page.home.components.HomeHeader
import es.jvbabi.overmail.page.home.components.SearchField
import es.jvbabi.overmail.page.home.components.ViewSettings
import es.jvbabi.overmail.page.home.components.list.*
import es.jvbabi.overmail.page.home.components.search.ActiveSearchFilters
import es.jvbabi.overmail.page.home.components.search.SearchEvent
import es.jvbabi.overmail.page.home.components.search.SearchState
import es.jvbabi.overmail.page.home.components.search.PREVIEW_SEARCH
import es.jvbabi.overmail.page.home.components.search.SearchPromptTexts
import es.jvbabi.overmail.page.home.components.search.SearchResultsList
import es.jvbabi.overmail.page.home.components.search.SearchSuggestionRow
import es.jvbabi.overmail.page.home.components.search.displayName
import es.jvbabi.overmail.page.home.components.search.searchPrompt
import es.jvbabi.overmail.page.home.components.search.SearchViewModel
import es.jvbabi.overmail.page.home.components.stack.StackCardBody
import es.jvbabi.overmail.ui.lift.LiftState
import es.jvbabi.overmail.ui.lift.LocalLiftState
import es.jvbabi.overmail.ui.lift.rememberLiftState
import es.jvbabi.overmail.ui.theme.AppTheme
import es.jvbabi.overmail.utils.ProgressiveDirection
import es.jvbabi.overmail.utils.progressiveBackground
import es.jvbabi.overmail.utils.progressiveBackgroundBlur
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import overmail.app.shared.generated.resources.Res
import overmail.app.shared.generated.resources.home_filter_labels
import overmail.app.shared.generated.resources.home_search_placeholder
import overmail.app.shared.generated.resources.home_search_prompt_lead
import overmail.app.shared.generated.resources.home_search_reset
import com.phosphor.icons.PhIcons
import com.phosphor.icons.regular.X
import kotlin.uuid.Uuid

/** Blur at the very top and bottom edge, strong enough that the list behind turns into colour. */
private val EDGE_BLUR_RADIUS = 48.dp

/**
 * [focusSearch] puts the cursor into the search, once: [onSearchFocused] says it is done, and the
 * request is taken back. [openArchive] turns the view to the archive the same way, see
 * [onArchiveOpened]. [onOpenEmail] opens the page of a mail that was tapped.
 */
@Composable
fun ListScreen(
    focusSearch: Boolean = false,
    onSearchFocused: () -> Unit = {},
    openArchive: Boolean = false,
    onArchiveOpened: () -> Unit = {},
    onOpenEmail: (Uuid) -> Unit = {},
    onAskAgent: (AiPrompt) -> Unit = {},
) {
    val homeViewModel = koinViewModel<HomeViewModel>()
    val homeState by homeViewModel.state.collectAsStateWithLifecycle()
    val viewViewModel = koinViewModel<ViewViewModel>()
    val content by viewViewModel.content.collectAsStateWithLifecycle()
    val viewState by viewViewModel.viewState.collectAsStateWithLifecycle()
    val listBodies by viewViewModel.bodies.collectAsStateWithLifecycle()
    val viewSettingsViewModel = koinViewModel<ViewSettingsViewModel>()
    val viewSettingsState by viewSettingsViewModel.state.collectAsStateWithLifecycle()
    val searchViewModel = koinViewModel<SearchViewModel>()
    val searchState by searchViewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(openArchive) {
        if (!openArchive) return@LaunchedEffect
        // A search left open would be all there is to see of it.
        searchViewModel.onEvent(SearchEvent.Reset)
        viewViewModel.onEvent(ViewEvent.SetViewState(ViewState.Archive))
        onArchiveOpened()
    }

    ListContent(
        liftState = LocalLiftState.current,
        homeState = homeState,
        viewState = viewState,
        searchState = searchState,
        content = content,
        viewSettingsState = viewSettingsState,
        listBodies = listBodies,
        onSearchEvent = searchViewModel::onEvent,
        onViewStateChange = { viewViewModel.onEvent(ViewEvent.SetViewState(it)) },
        onLoadListBody = { viewViewModel.onEvent(ViewEvent.LoadBody(it)) },
        onViewSettingsEvent = viewSettingsViewModel::onEvent,
        focusSearch = focusSearch,
        onSearchFocused = onSearchFocused,
        onOpenEmail = onOpenEmail,
        onAskAgent = onAskAgent,
    )
}

@Composable
private fun ListContent(
    /** What a card is lifted by; its host lies over the whole app, see [LocalLiftState]. */
    liftState: LiftState,
    homeState: HomeState,
    viewState: ViewState,
    searchState: SearchState,
    content: ViewContentState,
    viewSettingsState: ViewSettingsState,
    listBodies: Map<Uuid, StackCardBody>,
    onViewStateChange: (ViewState) -> Unit,
    onLoadListBody: (Uuid) -> Unit,
    onViewSettingsEvent: (ViewSettingsEvent) -> Unit,
    focusSearch: Boolean = false,
    onSearchFocused: () -> Unit = {},
    onOpenEmail: (Uuid) -> Unit = {},
    onAskAgent: (AiPrompt) -> Unit = {},
    onSearchEvent: (event: SearchEvent) -> Unit,
) {
    val localDensity = LocalDensity.current
    val hazeState = rememberHazeState()
    val bottomNavBarHeight = LocalBottomNavBarHeight.current
    var topHeight by remember { mutableStateOf(0.dp) }
    // Only a tint: an opaque edge would hide the blur exactly where it is strongest.
    val edgeTint = MaterialTheme.colorScheme.background

    val listPreview = remember(liftState) { ListMailPreview(liftState) }
    // A finger on a row may be a tap that opens the mail as well as a press that previews it:
    // either way what it says is wanted, and it is on its way before the finger is lifted.
    LaunchedEffect(listPreview.email?.id) { listPreview.email?.let { onLoadListBody(it.id) } }

    // The mail last opened: its row alone grows into the page and back, see ViewItem. Saved, as
    // the list is composed anew on the way back.
    var sharedEmailId by rememberSaveable { mutableStateOf<String?>(null) }
    val openEmail = { id: Uuid ->
        sharedEmailId = id.toString()
        onOpenEmail(id)
    }
    val sharedEmail = sharedEmailId?.let(Uuid::parse)

    // Only before anything is there: a view that changed keeps showing the old mails meanwhile.
    val showsSkeleton = content.isLoading && content.results.isEmpty()
    val skeletonPulse = rememberSkeletonPulse()
    val reveal = remember { ListReveal() }
    reveal.update(showsSkeleton)

    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(focusSearch) {
        if (!focusSearch) return@LaunchedEffect
        searchFocus.requestFocus()
        onSearchFocused()
    }

    var isSearchFocused by remember { mutableStateOf(false) }
    // While searching, the header makes room for the results, and its settings are the list's alone.
    val isSearchOpen = isSearchFocused || searchState.isActive
    // Putting the keyboard away is done with searching, though it leaves the focus where it was.
    val focusManager = LocalFocusManager.current
    val ime = WindowInsets.ime
    LaunchedEffect(focusManager, ime, localDensity) {
        snapshotFlow { ime.getBottom(localDensity) > 0 }
            .distinctUntilChanged()
            .drop(1)
            .filter { !it }
            .collect { focusManager.clearFocus() }
    }

    // Back leads out of the search before it leads out of the list.
    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = isSearchOpen,
        onBackCompleted = {
            focusManager.clearFocus()
            onSearchEvent(SearchEvent.Reset)
        },
    )

    val promptTexts = SearchPromptTexts(
        lead = stringResource(Res.string.home_search_prompt_lead),
        modes = PersonMode.entries.associateWith { it.displayName() },
        labels = stringResource(Res.string.home_filter_labels),
    )
    val listState = rememberLazyListState()

    Scaffold { innerPadding ->
        Box(Modifier.fillMaxSize()) {
            val contentPadding = PaddingValues(
                top = topHeight,
                bottom = maxOf(bottomNavBarHeight, innerPadding.calculateBottomPadding()),
            )
            if (searchState.isActive) SearchResultsList(
                state = searchState,
                contentPadding = contentPadding,
                onOpenEmail = openEmail,
                onAskAgent = {
                    focusManager.clearFocus()
                    onAskAgent(searchPrompt(searchState.search, promptTexts))
                },
                onRetry = { onSearchEvent(SearchEvent.Retry) },
                onDrag = { focusManager.clearFocus() },
                preview = listPreview,
                sharedEmailId = sharedEmail,
                modifier = Modifier.hazeSource(hazeState),
            )
            else LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState),
                // Above the search, so the list is where it was once the search is over.
                state = listState,
                contentPadding = contentPadding,
            ) {
                if (showsSkeleton) itemsIndexed(LIST_SKELETON, contentType = { _, row -> row }) { _, row ->
                    ListSkeletonRow(row = row, pulse = skeletonPulse)
                }
                else itemsIndexed(content.results) { index, result ->
                    val modifier = Modifier.revealIn(reveal, index)
                    when (result) {
                        is ViewResult.Item -> Box(modifier) {
                            ViewItem(
                                item = result,
                                preview = listPreview,
                                onOpen = { openEmail(result.email.id) },
                                isShared = result.email.id == sharedEmail,
                                accountBar = accountBarOf(
                                    result.email,
                                    content.results.getOrNull(index - 1),
                                    content.results.getOrNull(index + 1),
                                ),
                            )
                        }
                        is ViewResult.Group -> ViewGroupComponent(
                            group = result,
                            senders = content.senders,
                            preview = listPreview,
                            onOpenEmail = openEmail,
                            sharedEmailId = sharedEmail,
                            modifier = modifier,
                        )
                    }
                }
            }

            // The header, the search and the filters in one: all of it at the top, the bottom is
            // the nav bar's.
            Box(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .progressiveBackgroundBlur(hazeState = hazeState, direction = ProgressiveDirection.TopToBottom, backgroundColor = MaterialTheme.colorScheme.background, startRadius = EDGE_BLUR_RADIUS)
                        .progressiveBackground(edgeTint, ProgressiveDirection.TopToBottom)
                        .onSizeChanged { (_, h) ->
                            topHeight = with(localDensity) { h.toDp() }
                        }
                        .padding(top = innerPadding.calculateTopPadding(), bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AnimatedVisibility(
                        visible = !isSearchOpen,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(HEADER_HEIGHT)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            HomeHeader(
                                currentUser = homeState.currentUser,
                                greeting = homeState.greeting,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .padding(top = animateDpAsState(if (isSearchOpen) 16.dp else 0.dp).value)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SearchField(
                            value = searchState.query,
                            onValueChange = { onSearchEvent(SearchEvent.SetQuery(it)) },
                            placeholder = stringResource(Res.string.home_search_placeholder),
                            loading = searchState.isSearching,
                            onSearch = { focusManager.clearFocus() },
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { isSearchFocused = it.hasFocus }
                                .focusRequester(searchFocus),
                        )

                        // Beside the field rather than in it: it takes back what was picked as
                        // well, not only what is typed.
                        AnimatedVisibility(
                            visible = searchState.isActive,
                            enter = fadeIn() + expandHorizontally(),
                            exit = fadeOut() + shrinkHorizontally(),
                        ) {
                            FilledTonalIconButton(
                                onClick = { onSearchEvent(SearchEvent.Reset) },
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .size(40.dp),
                            ) {
                                Icon(
                                    imageVector = PhIcons.Regular.X,
                                    contentDescription = stringResource(Res.string.home_search_reset),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Under the field rather than among the suggestions: what the search is on stays in
                    // sight once the keyboard is put away.
                    ActiveSearchFilters(state = searchState, onEvent = onSearchEvent)

                    AnimatedVisibility(
                        visible = isSearchFocused && (searchState.suggestedPeople.isNotEmpty() || searchState.suggestedLabels.isNotEmpty()),
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically(),
                    ) {
                        SearchSuggestionRow(state = searchState, onEvent = onSearchEvent)
                    }

                    AnimatedVisibility(
                        visible = !isSearchOpen,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        ViewSettings(
                            viewState = viewState,
                            state = viewSettingsState,
                            onViewStateChange = onViewStateChange,
                            onEvent = onViewSettingsEvent,
                        )
                    }
                }
            }

            ListMailPreviewCard(preview = listPreview, bodies = listBodies, onLoadBody = onLoadListBody)
        }
    }
}

@Composable
@Preview
private fun ListContentPreview() {
    AppTheme(dynamicColor = false) {
        ListContent(
            liftState = rememberLiftState(),
            homeState = HomeState(currentUser = PREVIEW_ACCOUNT),
            viewState = ViewState.MailboxWithArchive,
            searchState = SearchState(),
            onSearchEvent = {},
            content = PREVIEW_VIEW_CONTENT,
            viewSettingsState = ViewSettingsState(isFetchingImapAccounts = false),
            listBodies = emptyMap(),
            onViewStateChange = {},
            onLoadListBody = {},
            onViewSettingsEvent = {},
        )
    }
}

@Composable
@Preview
private fun ListContentSearchPreview() {
    AppTheme(dynamicColor = false) {
        ListContent(
            liftState = rememberLiftState(),
            homeState = HomeState(currentUser = PREVIEW_ACCOUNT),
            viewState = ViewState.MailboxWithArchive,
            searchState = PREVIEW_SEARCH,
            onSearchEvent = {},
            content = PREVIEW_VIEW_CONTENT,
            viewSettingsState = ViewSettingsState(isFetchingImapAccounts = false),
            listBodies = emptyMap(),
            onViewStateChange = {},
            onLoadListBody = {},
            onViewSettingsEvent = {},
            focusSearch = true,
        )
    }
}
