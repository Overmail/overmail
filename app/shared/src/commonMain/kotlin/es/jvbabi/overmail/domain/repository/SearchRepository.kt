package es.jvbabi.overmail.domain.repository

import es.jvbabi.overmail.domain.model.EmailSearch
import es.jvbabi.overmail.domain.model.EmailSearchHit
import es.jvbabi.overmail.domain.model.OvermailAccount
import es.jvbabi.overmail.domain.model.SearchSuggestions

/** The server's search over everything a mail says. What the device can find on its own is [EmailsRepository.getView]. */
interface SearchRepository {
    /** The mails that answer [search], best first, and at most [LIMIT] of them. Spam is left out. */
    suspend fun search(search: EmailSearch, user: OvermailAccount): Result<List<EmailSearchHit>>

    /** The people and labels the last words of [typed] may mean; the most frequent ones for a blank one. */
    suspend fun suggest(typed: String, user: OvermailAccount): Result<SearchSuggestions>

    companion object {
        /** The most the server answers. Who does not find a mail among them is better off typing another word. */
        const val LIMIT = 50
    }
}
