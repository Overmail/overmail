package es.jvbabi.overmail.page.home.components.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.phosphor.icons.PhIcons
import com.phosphor.icons.regular.Check
import com.phosphor.icons.regular.Tag
import com.phosphor.icons.regular.X
import es.jvbabi.overmail.domain.model.Label
import es.jvbabi.overmail.domain.model.Participant
import es.jvbabi.overmail.domain.model.PersonFilter
import es.jvbabi.overmail.domain.model.PersonMode
import es.jvbabi.overmail.domain.model.SearchSuggestions
import es.jvbabi.overmail.page.home.PREVIEW_ITEMS
import es.jvbabi.overmail.ui.components.ParticipantAvatar
import es.jvbabi.overmail.ui.theme.AppTheme
import es.jvbabi.overmail.utils.labelContentColor
import org.jetbrains.compose.resources.stringResource
import overmail.app.shared.generated.resources.*

private val CHIP_ICON = 18.dp

/** A long name or address must not take the whole line. */
private val MAX_CHIP_TEXT_WIDTH = 200.dp

/**
 * What the search is narrowed down to, right under the field and wrapping onto further lines, so
 * every one of them stays in sight. A tap on a person says which side of a mail is meant.
 */
@Composable
fun ActiveSearchFilters(
    state: SearchState,
    onEvent: (SearchEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current

    AnimatedVisibility(
        visible = state.people.isNotEmpty() || state.labels.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .animateContentSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.people.forEach { filter ->
                key(filter.participant.id) {
                    PersonFilterChip(
                        filter = filter,
                        onSetMode = { onEvent(SearchEvent.SetPersonMode(filter.participant.id, it)) },
                        onRemove = {
                            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
                            onEvent(SearchEvent.RemovePerson(filter.participant.id))
                        },
                    )
                }
            }
            state.labels.forEach { label ->
                key(label.id) {
                    InputChip(
                        selected = true,
                        onClick = {},
                        label = { ChipText(label.name) },
                        leadingIcon = { LabelIcon(label) },
                        trailingIcon = {
                            RemoveIcon(label.name) {
                                haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
                                onEvent(SearchEvent.RemoveLabel(label.id))
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonFilterChip(filter: PersonFilter, onSetMode: (PersonMode) -> Unit, onRemove: () -> Unit) {
    var choosesMode by remember { mutableStateOf(false) }
    val name = filter.participant.displayName

    Box {
        InputChip(
            selected = true,
            onClick = { choosesMode = true },
            label = {
                ChipText(
                    when (filter.mode) {
                        PersonMode.Either -> name
                        PersonMode.From -> stringResource(Res.string.home_filter_from_active, name)
                        PersonMode.To -> stringResource(Res.string.home_filter_to_active, name)
                    }
                )
            },
            leadingIcon = { ParticipantAvatar(filter.participant, size = CHIP_ICON) },
            trailingIcon = { RemoveIcon(name, onRemove) },
        )
        DropdownMenu(expanded = choosesMode, onDismissRequest = { choosesMode = false }) {
            PersonMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.displayName()) },
                    onClick = {
                        choosesMode = false
                        onSetMode(mode)
                    },
                    trailingIcon = if (mode == filter.mode) {
                        { Icon(PhIcons.Regular.Check, contentDescription = null, modifier = Modifier.size(CHIP_ICON)) }
                    } else null,
                )
            }
        }
    }
}

@Composable
internal fun PersonMode.displayName(): String = stringResource(
    when (this) {
        PersonMode.Either -> Res.string.home_search_mode_either
        PersonMode.From -> Res.string.home_filter_from
        PersonMode.To -> Res.string.home_filter_to
    }
)

/**
 * The people and labels what is typed may mean, while the search is focused; before anything is
 * typed, the most frequent ones. One line to swipe through, so the results below keep their room.
 */
@Composable
fun SearchSuggestionRow(
    state: SearchState,
    onEvent: (SearchEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.suggestedPeople, key = { "person-${it.id}" }) { participant ->
            AssistChip(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    onEvent(SearchEvent.AddPerson(participant))
                },
                label = { ChipText(participant.displayName) },
                leadingIcon = { ParticipantAvatar(participant, size = CHIP_ICON) },
                modifier = Modifier.animateItem(),
            )
        }
        items(state.suggestedLabels, key = { "label-${it.id}" }) { label ->
            AssistChip(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    onEvent(SearchEvent.AddLabel(label))
                },
                label = { ChipText(label.name) },
                leadingIcon = { LabelIcon(label) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun ChipText(text: String) {
    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = MAX_CHIP_TEXT_WIDTH))
}

@Composable
private fun LabelIcon(label: Label) {
    Icon(
        imageVector = PhIcons.Regular.Tag,
        contentDescription = null,
        tint = label.color.labelContentColor(),
        modifier = Modifier.size(CHIP_ICON),
    )
}

@Composable
private fun RemoveIcon(name: String, onRemove: () -> Unit) {
    Icon(
        imageVector = PhIcons.Regular.X,
        contentDescription = stringResource(Res.string.home_search_remove_filter, name),
        // As high as the chip, which the finger aims at, and not only as the cross.
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onRemove)
            .padding(6.dp)
            .size(14.dp),
    )
}

internal val PREVIEW_SEARCH: SearchState by lazy {
    val email = PREVIEW_ITEMS.first().email
    val people: List<Participant> = PREVIEW_ITEMS.map { it.email.sentBy }.distinctBy { it.id }
    SearchState(
        query = "rechnung",
        people = listOf(PersonFilter(people.first(), PersonMode.From)),
        labels = email.labels.take(1),
        suggestions = SearchSuggestions(people = people.drop(1).take(3), peopleWords = 1, labels = email.labels, labelWords = 1),
    )
}

@Composable
@Preview
private fun SearchFiltersPreview() {
    AppTheme(dynamicColor = false) {
        Surface {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActiveSearchFilters(state = PREVIEW_SEARCH, onEvent = {})
                SearchSuggestionRow(state = PREVIEW_SEARCH, onEvent = {})
            }
        }
    }
}
