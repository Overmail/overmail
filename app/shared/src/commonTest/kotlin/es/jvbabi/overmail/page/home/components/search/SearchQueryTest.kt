package es.jvbabi.overmail.page.home.components.search

import es.jvbabi.overmail.domain.model.AiPrompt
import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.PersonFilter
import es.jvbabi.overmail.domain.model.PersonMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchQueryTest {
    @Test
    fun theWordsASuggestionWasFoundByGo() {
        assertEquals("plan ", queryWithout("plan anna berg", "plan anna berg", words = 2))
        assertEquals("", queryWithout("anna", "anna", words = 1))
        assertEquals("plan  anna".take(5), queryWithout("plan  anna", "plan  anna", words = 1))
        // Found for nothing typed, there is nothing to take out.
        assertEquals("plan", queryWithout("plan", "plan", words = 0))
    }

    @Test
    fun whatWasTypedSinceIsLookedAt() {
        // The word has gone on: it is still the one.
        assertEquals("plan ", queryWithout("plan ann", "plan an", words = 1))
        // Another one behind it stays.
        assertEquals("plan ber", queryWithout("plan anna ber", "plan an", words = 1))
        assertEquals("plan ber", queryWithout("plan an ber", "plan an ", words = 1))
        // Another text altogether stays as it is.
        assertEquals("urlaub", queryWithout("urlaub", "plan an", words = 1))
    }

    @Test
    fun aMailOnTheDevicePassesTheFiltersLikeOnTheServer() {
        val mail = email(1, from = ANNA, to = listOf(BEN), labels = listOf(UNI))
        fun passes(vararg people: PersonFilter) = mail.passes(EmailSearch(people = people.toList()))

        // Any of the senders, but every one of the others.
        assertTrue(passes(PersonFilter(ANNA, PersonMode.From), PersonFilter(CLEO, PersonMode.From)))
        assertFalse(passes(PersonFilter(BEN, PersonMode.From)))
        assertTrue(passes(PersonFilter(ANNA, PersonMode.Either), PersonFilter(BEN, PersonMode.Either)))
        assertFalse(passes(PersonFilter(BEN, PersonMode.To), PersonFilter(CLEO, PersonMode.To)))

        assertTrue(mail.passes(EmailSearch(labels = listOf(UNI))))
        assertFalse(mail.passes(EmailSearch(labels = listOf(UNI, BILLS))))
    }

    @Test
    fun aSearchBecomesAQuestionWithALinePerFilter() {
        val texts = SearchPromptTexts(
            lead = "Search my mails",
            modes = mapOf(PersonMode.Either to "From or to", PersonMode.From to "From", PersonMode.To to "To"),
            labels = "Labels",
        )
        val prompt = searchPrompt(
            EmailSearch(
                text = "invoice",
                people = listOf(PersonFilter(ANNA, PersonMode.From), PersonFilter(BEN, PersonMode.To), PersonFilter(CLEO, PersonMode.From)),
                labels = listOf(UNI),
            ),
            texts,
        )

        assertEquals("Search my mails: invoice\nFrom: @Anna @Cleo\nTo: @Ben\nLabels: #Uni", prompt.text)
        assertEquals(AiPrompt.Purpose.Search, prompt.purpose)
        assertEquals("Search my mails\nLabels: #Uni", searchPrompt(EmailSearch(labels = listOf(UNI)), texts).text)
    }
}
