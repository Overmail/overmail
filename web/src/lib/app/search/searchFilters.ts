import type {EmailParticipant} from "$lib/repository/EmailRepository.svelte";

/**
 * What a person is to the mails a search is narrowed down to: part of them either way, their
 * sender, or a recipient. Named like the parameters of the api, in the order Tab walks them.
 */
export const PERSON_MODES = ["with", "from", "to"] as const;
export type PersonMode = (typeof PERSON_MODES)[number];

export type PersonFilter = {person: EmailParticipant; mode: PersonMode};

export function nextMode(mode: PersonMode, step: 1 | -1): PersonMode {
    return PERSON_MODES[(PERSON_MODES.indexOf(mode) + step + PERSON_MODES.length) % PERSON_MODES.length];
}

/** The part of a search somebody may be typing a person in. */
export type PersonDraft = {
    /** What to look for people with; empty right behind a prefix. */
    text: string;
    /** Set when it stands behind `von:` or `an:`: what the prefix says, and where that begins. */
    prefix: {mode: PersonMode; start: number} | null;
};

// The same prefixes the server reads, see `SearchQuery`. The last one counts: nothing behind it
// but what is being typed.
const PREFIX = /(?<![\p{L}\p{N}])(von|from|an|to):\s*(?!.*(?<![\p{L}\p{N}])(?:von|from|an|to):)(.*)$/iu;

/** What of [before], the text in front of the caret, may be a person; null when there is nothing to go by. */
export function personDraft(before: string): PersonDraft | null {
    const match = PREFIX.exec(before);
    if (match) {
        const mode = ["von", "from"].includes(match[1].toLowerCase()) ? "from" : "to";
        return {text: match[2], prefix: {mode, start: match.index}};
    }

    // One letter is the beginning of half the address book.
    const last = before.trim().split(/\s+/).at(-1) ?? "";
    return Array.from(last).length >= 2 ? {text: before, prefix: null} : null;
}

/** Where the last [count] words of [text] begin. */
export function startOfLastWords(text: string, count: number): number {
    if (count === 0) return text.length;

    let start = text.length;
    for (const word of [...text.matchAll(/\S+/g)].slice(-count).reverse()) start = word.index;
    return start;
}

/** The people [typed] ends with, and how many of its last words they were found by. */
export async function findPeople(
    typed: string,
    signal?: AbortSignal,
): Promise<{words: number; people: EmailParticipant[]}> {
    const response = await fetch(`/api/emails/search/people?${new URLSearchParams({query: typed})}`, {signal});
    // Nobody rather than an error, like the other pickers: the mails below say when the server is gone.
    if (!response.ok) return {words: 0, people: []};

    const data: {
        words: number;
        people: {
            id: string;
            name: string | null;
            address: string;
            avatar_url: string | null;
            avatar_padding: number | null;
        }[];
    } = await response.json();

    return {
        words: data.words,
        people: data.people.map(({avatar_url, avatar_padding, ...person}) => ({
            ...person,
            avatarUrl: avatar_url,
            avatarPadding: avatar_padding,
        })),
    };
}
