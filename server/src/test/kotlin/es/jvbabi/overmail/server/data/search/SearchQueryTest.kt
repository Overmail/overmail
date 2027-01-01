package es.jvbabi.overmail.server.data.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How text is folded, compared and marked; which mails that finds is EmailSearchTest. */
class SearchQueryTest {

    private fun Highlighted.marked() = matches.map { text.substring(it.first, it.last + 1) }

    @Test
    fun `text is folded into words with a space around each`() {
        assertEquals(" ihre stromrechnung nr 42 ", foldForIndex(listOf("Ihre STROMRECHNUNG, Nr. 42!")))
        assertEquals(" gruesse aus der cafe strasse ", foldForIndex(listOf("Grüße aus der", "Café-Straße")))
        // An umlaut typed as a letter and its dots is the same umlaut, and a zero width space is nothing.
        assertEquals(" gruen ", foldForIndex(listOf("gr\u200Bu\u0308n")))
        assertEquals(" ", foldForIndex(listOf(null, "--")))
    }

    @Test
    fun `a hit is marked where it stands in the original text`() {
        assertEquals(listOf("rechnung"), SearchQuery("RECHNUNG").highlight("Stromrechnungen", emptySet()).marked())
        assertEquals(listOf("Grüße"), SearchQuery("gruesse").highlight("Viele Grüße", emptySet()).marked())
        // Half of a spelled out umlaut is still that one letter.
        assertEquals(listOf("grü"), SearchQuery("gru").highlight("grün", emptySet()).marked().map { it.lowercase() })
    }

    @Test
    fun `a typo is marked as the whole word, and only where the term was corrected`() {
        val query = SearchQuery("rechnugn")
        assertEquals(listOf("Rechnung"), query.highlight("Ihre Rechnung", setOf("rechnugn")).marked())
        assertEquals(emptyList(), query.highlight("Ihre Rechnung", emptySet()).marked())
    }

    @Test
    fun `short terms only count at the beginning of a word`() {
        assertEquals(listOf("ag", "AG"), SearchQuery("ag").highlight("Montag agil bei der AG", emptySet()).marked())
    }

    @Test
    fun `typos are allowed by length, and never in a number`() {
        fun close(word: String, token: String) = word.isCloseTo(token, allowedTypos(token))

        assertTrue(close("rechnung", "rechnugn"))
        assertTrue(close("rechnungsnummer", "rechnugn"))
        assertTrue(close("apple", "aple"))
        // Short ones have to be the whole word: nearly everything begins close to them.
        assertFalse(close("temporaer", "team"))
        assertFalse(close("2025", "2026"))
        assertFalse(close("tag", "tax"))
    }

    @Test
    fun `an excerpt is the stretch with the most terms in it`() {
        val filler = "Lorem ipsum dolor sit amet. ".repeat(20)
        val body = "Ein Team. $filler Die Abrechnung für das Team liegt bei. $filler"
        val excerpt = SearchQuery("abrechnung team").excerpt(body, emptySet())

        assertEquals(listOf("Abrechnung", "Team"), excerpt.marked())
        assertTrue(excerpt.text.startsWith("…") && excerpt.text.endsWith("…"))
        assertTrue(excerpt.text.length <= 182)
    }

    @Test
    fun `an excerpt without a hit is the beginning`() {
        val excerpt = SearchQuery("nichts").excerpt("Hallo Welt", emptySet())
        assertEquals(Highlighted("Hallo Welt", emptyList()), excerpt)
        assertEquals("", SearchQuery("nichts").excerpt("", emptySet()).text)
    }

    @Test
    fun `a body is read from the html when the text says nothing`() {
        assertEquals(
            "Ihre Abrechnung für den Monat Dezember liegt bereit",
            readableBody("Bitte html anzeigen", "<p>Ihre <b>Abrechnung</b> für den Monat Dezember</p><p>liegt bereit</p>"),
        )
        // Of a url the host stays, and lines drawn with dashes go.
        assertEquals("Siehe www.example.com hier", readableBody("Siehe https://www.example.com/a?utm=xyz\n------\nhier", null))
    }
}
