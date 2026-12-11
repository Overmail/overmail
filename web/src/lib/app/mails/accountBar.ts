import type {EmailAccount} from "$lib/repository/EmailRepository.svelte";

/**
 * The bar at the side of a mail row that says which mailbox it came in through.
 *
 * Rows of the same mailbox one under the other draw one bar between them: only the first of such a
 * run is rounded at the top and only the last at the bottom, everything between is square and runs
 * the full height of its row. A header between two rows ends the run, and so does a row whose mail
 * is not here yet -- a bar does not promise what it cannot see.
 */
export type AccountBar = {
    color: string;
    /** Whether the row above belongs to the same run, so this one is square at the top. */
    joinsAbove: boolean;
    /** Whether the row below does, so this one is square at the bottom. */
    joinsBelow: boolean;
};

/**
 * The bar of a row of [account], between the mailboxes of the rows above and below it -- undefined
 * for a header, a gap or a mail that has not arrived. None for a mailbox without a colour.
 */
export function accountBar(
    account: EmailAccount,
    above: string | undefined,
    below: string | undefined,
): AccountBar | null {
    if (account.color === null) return null;

    return {
        color: account.color,
        joinsAbove: above === account.id,
        joinsBelow: below === account.id,
    };
}
