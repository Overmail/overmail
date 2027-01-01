package es.jvbabi.overmail.page.home.components.search

import es.jvbabi.overmail.domain.model.AiPrompt
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.PersonMode

/** What the lines of a [searchPrompt] are called, in the language of the app. */
data class SearchPromptTexts(
    val lead: String,
    val modes: Map<PersonMode, String>,
    val labels: String,
)

/**
 * [search] as a question to the assistant, the web app's `assistantPrompt`: what was typed, and a
 * line for every kind of filter. What the assistant is to do with it the server adds, which the
 * purpose tells it.
 */
fun searchPrompt(search: EmailSearch, texts: SearchPromptTexts): AiPrompt {
    val segments = mutableListOf<AiPrompt.Segment>()
    val typed = search.text.trim()
    segments += AiPrompt.Segment.Text(if (typed.isEmpty()) texts.lead else "${texts.lead}: $typed")

    fun addLine(name: String, references: List<AiPrompt.Segment>) {
        if (references.isEmpty()) return
        segments += AiPrompt.Segment.Text("\n$name: ")
        references.forEachIndexed { index, reference ->
            if (index > 0) segments += AiPrompt.Segment.Text(" ")
            segments += reference
        }
    }

    PersonMode.entries.forEach { mode ->
        addLine(texts.modes.getValue(mode), search.people.filter { it.mode == mode }.map { AiPrompt.Segment.Person(it.participant) })
    }
    addLine(texts.labels, search.labels.map { AiPrompt.Segment.Label(it) })

    return AiPrompt(segments, AiPrompt.Purpose.Search)
}
