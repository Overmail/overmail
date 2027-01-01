import type {PickedLabel} from "$lib/app/labels/labelSearch";
import type {EmailParticipant} from "$lib/repository/EmailRepository.svelte";

/**
 * What a person is to the mails a search is narrowed down to: part of them either way, their
 * sender, or a recipient. Named like the parameters of the api, in the order Tab walks them.
 */
export const PERSON_MODES = ["with", "from", "to"] as const;
export type PersonMode = (typeof PERSON_MODES)[number];

/** Something a search can be narrowed down to. */
export type SearchSubject = {kind: "person"; person: EmailParticipant} | {kind: "label"; label: PickedLabel};

/** One that it is narrowed down to; a label has no modes, a mail carries it or not. */
export type SearchFilter =
    | {kind: "person"; person: EmailParticipant; mode: PersonMode}
    | {kind: "label"; label: PickedLabel};

/** What tells two of them apart, whatever the mode. */
export function subjectKey(subject: SearchSubject): string {
    return `${subject.kind}-${subject.kind === "person" ? subject.person.id : subject.label.id}`;
}

export function nextMode(mode: PersonMode, step: 1 | -1): PersonMode {
    return PERSON_MODES[(PERSON_MODES.indexOf(mode) + step + PERSON_MODES.length) % PERSON_MODES.length];
}

/** The part of a search somebody may be typing a person or a label in. */
export type FilterDraft = {
    /** What to look for them with; empty right behind a prefix. */
    text: string;
    /** Set when it stands behind `von:`, `an:` or `tag:`: what the prefix asks for, and where that begins. */
    prefix: FilterPrefix | null;
};

export type FilterPrefix = {start: number} & ({kind: "person"; mode: PersonMode} | {kind: "label"});

// The same prefixes the server reads, see `SearchQuery`. The last one counts: nothing behind it
// but what is being typed.
const PREFIX = /(?<![\p{L}\p{N}])(von|from|an|to|tags?|labels?):\s*(?!.*(?<![\p{L}\p{N}])(?:von|from|an|to|tags?|labels?):)(.*)$/iu;

/** What of [before], the text in front of the caret, may be a person or a label; null when there is nothing to go by. */
export function filterDraft(before: string): FilterDraft | null {
    const match = PREFIX.exec(before);
    if (match) {
        const [, name, text] = match;
        const start = match.index;
        if (/^(tag|label)/i.test(name)) return {text, prefix: {kind: "label", start}};
        return {text, prefix: {kind: "person", mode: /^(von|from)$/i.test(name) ? "from" : "to", start}};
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

/** What was found of one kind, and how many of the last words it was found by. */
export type Suggested = {words: number; subjects: SearchSubject[]};
export type Suggestions = {people: Suggested; labels: Suggested};

export const NO_SUGGESTIONS: Suggestions = {
    people: {words: 0, subjects: []},
    labels: {words: 0, subjects: []},
};

/** The people and the labels [typed] ends with. */
export async function findSuggestions(typed: string, signal?: AbortSignal): Promise<Suggestions> {
    const response = await fetch(`/api/emails/search/suggestions?${new URLSearchParams({query: typed})}`, {signal});
    // None rather than an error, like the other pickers: the mails below say when the server is gone.
    if (!response.ok) return NO_SUGGESTIONS;

    const {people, labels}: {
        people: {
            words: number;
            matches: {
                id: string;
                name: string | null;
                address: string;
                avatar_url: string | null;
                avatar_padding: number | null;
            }[];
        };
        labels: {words: number; matches: PickedLabel[]};
    } = await response.json();

    return {
        people: {
            words: people.words,
            subjects: people.matches.map(({avatar_url, avatar_padding, ...person}) => ({
                kind: "person",
                person: {...person, avatarUrl: avatar_url, avatarPadding: avatar_padding},
            })),
        },
        labels: {words: labels.words, subjects: labels.matches.map((label) => ({kind: "label", label}))},
    };
}
