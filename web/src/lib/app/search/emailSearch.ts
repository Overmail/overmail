import type {SearchFilter} from "$lib/app/search/searchFilters";

/** A text with the stretches that were searched for; `end` is exclusive, to match String.slice. */
export type MatchableText = {
    text: string;
    matches: {start: number; end: number}[];
};

export type EmailSearchResult = {
    id: string;
    /** Null for a mail without one. */
    subject: MatchableText | null;
    from: {
        name: MatchableText | null;
        address: MatchableText;
    };
    avatarUrl: string | null;
    avatarPadding: number | null;
    to: string[];
    date: string;
    /** Where in the text the words were found, or how it begins; null for a mail without text. */
    excerpt: MatchableText | null;
    /** The words the mail was found without, as they were typed. */
    missing: string[];
};

/**
 * The mails that answer [query] and pass [filters], best first; the newest ones for an
 * empty query. Throws when the server does not answer.
 */
export async function findEmails(
    query: string,
    filters: SearchFilter[] = [],
    signal?: AbortSignal,
): Promise<EmailSearchResult[]> {
    const parameters = new URLSearchParams({query});
    // One parameter per mode of a person and one for the labels, each a list of ids.
    for (const filter of filters) {
        const [name, id] = filter.kind === "person" ? [filter.mode, filter.person.id] : ["labels", filter.label.id];
        const ids = parameters.get(name);
        parameters.set(name, ids === null ? id : `${ids},${id}`);
    }

    const response = await fetch(`/api/emails/search?${parameters}`, {signal});
    if (!response.ok) throw new Error(`The search answered ${response.status}`);

    const data: {
        emails: {
            id: string;
            subject: MatchableText | null;
            from: {name: MatchableText | null; address: MatchableText};
            avatar_url: string | null;
            avatar_padding: number | null;
            to: string[];
            date: string;
            excerpt: MatchableText | null;
            missing: string[];
        }[];
    } = await response.json();

    return data.emails.map(({avatar_url, avatar_padding, ...email}) => ({
        ...email,
        avatarUrl: avatar_url,
        avatarPadding: avatar_padding,
    }));
}

/** Splits a text into plain and highlighted parts along its matches. */
export function matchParts(matchable: MatchableText): {text: string; matched: boolean}[] {
    const parts: {text: string; matched: boolean}[] = [];
    let position = 0;
    for (const match of matchable.matches) {
        if (match.start > position) parts.push({text: matchable.text.slice(position, match.start), matched: false});
        parts.push({text: matchable.text.slice(match.start, match.end), matched: true});
        position = match.end;
    }
    if (position < matchable.text.length) parts.push({text: matchable.text.slice(position), matched: false});
    return parts;
}
