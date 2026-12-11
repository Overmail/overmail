package es.jvbabi.overmail.page.home.components.list

import androidx.compose.ui.graphics.Color
import es.jvbabi.overmail.domain.model.Email
import es.jvbabi.overmail.domain.repository.ViewResult

/**
 * The bar at the side of a mail row that says which mailbox it came in through -- the same as the
 * web app's `accountBar.ts`.
 *
 * Rows of the same mailbox one under the other draw one bar between them: only the first of such a
 * run is rounded at the top and only the last at the bottom, everything between is square and runs
 * the full height of its row. A group between two rows ends the run.
 */
data class AccountBar(
    val color: Color,
    /** Whether the row above belongs to the same run, so this one is square at the top. */
    val joinsAbove: Boolean,
    /** Whether the row below does, so this one is square at the bottom. */
    val joinsBelow: Boolean,
)

/**
 * The bar of the row of [email], between the results above and below it in the same list. None
 * for a mailbox without a colour.
 */
fun accountBarOf(email: Email, above: ViewResult?, below: ViewResult?): AccountBar? {
    val color = email.imapAccount.color ?: return null
    val account = email.imapAccount.id

    return AccountBar(
        color = color,
        joinsAbove = (above as? ViewResult.Item)?.email?.imapAccount?.id == account,
        joinsBelow = (below as? ViewResult.Item)?.email?.imapAccount?.id == account,
    )
}
