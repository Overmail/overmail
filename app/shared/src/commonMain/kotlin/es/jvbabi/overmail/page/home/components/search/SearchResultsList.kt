package es.jvbabi.overmail.page.home.components.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.phosphor.icons.PhIcons
import com.phosphor.icons.regular.Sparkle
import es.jvbabi.overmail.domain.model.EmailSearchHit
import es.jvbabi.overmail.domain.model.HighlightedText
import es.jvbabi.overmail.domain.repository.SearchRepository
import es.jvbabi.overmail.page.home.PREVIEW_ITEMS
import es.jvbabi.overmail.page.home.components.list.ListMailPreview
import es.jvbabi.overmail.page.home.components.list.ListSkeletonRow
import es.jvbabi.overmail.page.home.components.list.SkeletonRow
import es.jvbabi.overmail.page.home.components.list.rememberSkeletonPulse
import es.jvbabi.overmail.ui.components.LabelBadges
import es.jvbabi.overmail.ui.components.ParticipantAvatar
import es.jvbabi.overmail.ui.lift.liftOnLongPress
import es.jvbabi.overmail.ui.theme.AppTheme
import es.jvbabi.overmail.ui.transition.mailRow
import es.jvbabi.overmail.utils.sentAtLabel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import org.jetbrains.compose.resources.stringResource
import overmail.app.shared.generated.resources.*
import kotlin.uuid.Uuid

/** As many as fill a tall screen; the results are not grouped, so there are no headers between them. */
private const val SKELETON_ROWS = 12

/**
 * What the search found, in place of the list: the best match first rather than the newest, with
 * the words marked that it was found by. Asking the assistant comes last, for when none of them is
 * the one.
 */
@Composable
fun SearchResultsList(
    state: SearchState,
    contentPadding: PaddingValues,
    onOpenEmail: (Uuid) -> Unit,
    onAskAgent: () -> Unit,
    onRetry: () -> Unit,
    /** The results are being looked through: the keyboard is in the way. */
    onDrag: () -> Unit,
    modifier: Modifier = Modifier,
    preview: ListMailPreview? = null,
    /** The mail last opened, whose row grows into its page and back. */
    sharedEmailId: Uuid? = null,
) {
    val listState = rememberLazyListState()

    // Another search starts at its best match, wherever the one before was scrolled to. Not the
    // first one: coming back to the results finds them as they were left.
    val answered by rememberUpdatedState(state.answeredSearch)
    LaunchedEffect(listState) { snapshotFlow { answered }.drop(1).collect { listState.scrollToItem(0) } }

    val currentOnDrag by rememberUpdatedState(onDrag)
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { currentOnDrag() }
    }

    val skeletonPulse = rememberSkeletonPulse()
    val results = state.results

    LazyColumn(modifier = modifier.fillMaxSize(), state = listState, contentPadding = contentPadding) {
        // Only before the first answer; from then on the results stay until the next ones are in.
        if (results == null) {
            items(SKELETON_ROWS) { ListSkeletonRow(row = SkeletonRow.Mail, pulse = skeletonPulse) }
            return@LazyColumn
        }

        if (results.isLocal) item(key = "offline") { OfflineNotice(onRetry) }

        if (results.rows.isEmpty()) item(key = "empty") {
            Text(
                text = stringResource(Res.string.home_search_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        items(results.rows, key = { it.hit.emailId.toString() }, contentType = { "result" }) { row ->
            SearchResultRow(
                row = row,
                preview = preview,
                isShared = row.hit.emailId == sharedEmailId,
                onOpen = { onOpenEmail(row.hit.emailId) },
                modifier = Modifier.animateItem(),
            )
        }

        if (!results.isLocal && results.rows.size >= SearchRepository.LIMIT) item(key = "limit") {
            Text(
                text = stringResource(Res.string.home_search_limit, SearchRepository.LIMIT),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        // The assistant is on the server as well.
        if (!results.isLocal) item(key = "assistant") { AskAgentRow(onAskAgent) }
    }
}

@Composable
private fun OfflineNotice(onRetry: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(Res.string.home_search_offline),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) {
            Text(stringResource(Res.string.home_search_retry))
        }
    }
}

@Composable
private fun AskAgentRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            // In line with the rows above: the icon is centred where their avatars are.
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = PhIcons.Regular.Sparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(text = stringResource(Res.string.home_search_ai_title), style = MaterialTheme.typography.titleSmall)
    }
}

/** A mail that was found, laid out like a row of the list. */
@Composable
private fun SearchResultRow(
    row: SearchRow,
    preview: ListMailPreview?,
    isShared: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hit = row.hit
    val email = row.email
    val isUnread = email?.isRead == false
    val fontWeight = if (isUnread) FontWeight.Bold else FontWeight.Normal
    var bounds by remember { mutableStateOf(Rect.Zero) }

    Row(
        modifier = modifier
            .onGloballyPositioned { bounds = it.boundsInRoot() }
            .then(if (isShared) Modifier.mailRow(hit.emailId) else Modifier)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onOpen)
            // Inside the click, so the release of a long press is not a click as well.
            .then(
                if (preview == null || email == null) Modifier
                else Modifier.liftOnLongPress(preview.lift, preview, onPress = { preview.prepare(email, bounds) })
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ParticipantAvatar(
            participant = hit.sender,
            size = 36.dp,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)),
        )
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth()) {
                Row(Modifier.weight(1f).alignByBaseline()) {
                    Text(
                        text = hit.senderName.marked(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = fontWeight,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isUnread) Spacer(
                        Modifier
                            .align(Alignment.CenterVertically)
                            .padding(start = 6.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = sentAtLabel(hit.sentAt),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = fontWeight,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Text(
                text = hit.subject?.marked() ?: AnnotatedString(stringResource(Res.string.email_no_subject)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = fontWeight,
                color = if (hit.subject == null) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (hit.excerpt != null) Text(
                text = hit.excerpt.marked(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (hit.missing.isNotEmpty()) Text(
                text = buildAnnotatedString {
                    append(stringResource(Res.string.home_search_without))
                    hit.missing.forEach { word ->
                        append(' ')
                        withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(word) }
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (!email?.labels.isNullOrEmpty()) LabelBadges(
                labels = email.labels,
                small = true,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** The text with what was searched for standing out, in a row that is bold for an unread mail as well. */
@Composable
private fun HighlightedText.marked(): AnnotatedString {
    val style = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    return remember(this, style) {
        buildAnnotatedString {
            append(text)
            matches.forEach { range -> addStyle(style, range.first, (range.last + 1).coerceAtMost(text.length)) }
        }
    }
}

@Composable
@Preview
private fun SearchResultsPreview() {
    val rows = PREVIEW_ITEMS.take(4).map { (email) ->
        val subject = email.subject.orEmpty()
        SearchRow(
            hit = EmailSearchHit(
                emailId = email.id,
                sender = email.sentBy,
                senderName = HighlightedText(email.sentBy.displayName),
                subject = HighlightedText(subject, listOf(0..minOf(3, subject.lastIndex))),
                sentAt = email.sentAt,
                excerpt = email.preview?.let { HighlightedText(it) },
                missing = if (email.isRead) listOf("rechnung") else emptyList(),
            ),
            email = email,
        )
    }
    AppTheme(dynamicColor = false) {
        Surface {
            SearchResultsList(
                state = PREVIEW_SEARCH.copy(results = SearchResults(rows)),
                contentPadding = PaddingValues(),
                onOpenEmail = {},
                onAskAgent = {},
                onRetry = {},
                onDrag = {},
            )
        }
    }
}
