import {findEmails, type EmailSearchResult} from "$lib/app/search/emailSearch";
import {
    findPeople,
    nextMode,
    personDraft,
    startOfLastWords,
    type PersonFilter,
    type PersonMode,
} from "$lib/app/search/peopleSearch";
import type {EmailParticipant} from "$lib/repository/EmailRepository.svelte";

/** How long the typing has to pause before it is searched for. */
const DEBOUNCE_MS = 150;

/** One line of what is offered: a person to narrow the search down to, or a mail. */
export type SearchOption =
    | {kind: "person"; key: string; person: EmailParticipant}
    | {kind: "email"; key: string; email: EmailSearchResult};

/**
 * The header's search: people as filters, text behind them, and what the two find.
 *
 * Everything the keyboard does is in here and the component only hands the keys over. The focus
 * never leaves the input -- [selectedFilter] is a filter the keys are about, not one in focus.
 */
export class EmailSearchViewModel {
    filters: PersonFilter[] = $state([]);
    query = $state("");
    /** Where in [query] the caret is; what stands in front of it is what people are looked for with. */
    caret = $state(0);

    /** The filter the arrow keys are on, null while they are in the text. */
    selectedFilter: number | null = $state(null);

    results: EmailSearchResult[] = $state([]);
    private foundPeople: EmailParticipant[] = $state([]);
    /** What [foundPeople] were found by: the text in front of the caret, and how many of its last words. */
    private foundBy: {before: string; words: number} | null = $state(null);

    /** The mode picked for the person about to be added, null while the prefix or the default decides. */
    private pickedMode: PersonMode | null = $state(null);

    /** The option the arrow keys or the pointer went to, null until they did. */
    private pickedOption: string | null = $state(null);

    /** What [results] answer, null before the first answer. */
    private answered: string | null = $state(null);
    failed = $state(false);

    private timer: ReturnType<typeof setTimeout> | undefined;
    private emailRequest: AbortController | undefined;
    private peopleRequest: AbortController | undefined;

    readonly isBlank = $derived(this.query.trim() === "" && this.filters.length === 0);

    private readonly before = $derived(this.query.slice(0, this.caret));
    private readonly draft = $derived(personDraft(this.before));

    /** Identifies a search, to tell an answer to this one from an answer to the one before. */
    private readonly asked = $derived(
        JSON.stringify([this.query.trim(), this.filters.map(({person, mode}) => [person.id, mode])]),
    );

    /** Whether what is shown is still about something typed before. */
    readonly isSearching = $derived(!this.isBlank && !this.failed && this.answered !== this.asked);

    /**
     * Whom to offer. Only while the text in front of the caret is the one they were found by:
     * adding one takes those words out of it.
     */
    readonly people = $derived(
        this.foundBy?.before === this.before && this.draft !== null ? this.foundPeople : [],
    );

    readonly mode: PersonMode = $derived(this.pickedMode ?? this.prefixOfPeople?.mode ?? "with");

    readonly options: SearchOption[] = $derived([
        ...this.people.map((person) => ({kind: "person" as const, key: `person-${person.id}`, person})),
        ...this.results.map((email) => ({kind: "email" as const, key: `email-${email.id}`, email})),
    ]);

    /**
     * The option Enter takes. Until one was picked that is the best mail -- a name in a search is
     * a word like any other -- but the first person where a prefix asks for one or there is
     * nothing else.
     */
    readonly highlighted: number = $derived.by(() => {
        const picked = this.options.findIndex((option) => option.key === this.pickedOption);
        if (picked !== -1) return picked;
        if (this.options.length === 0) return -1;
        const firstEmail = this.people.length;
        const wantsPerson = this.prefixOfPeople !== null || (this.results.length === 0 && !this.isSearching);
        return this.people.length > 0 && wantsPerson ? 0 : firstEmail < this.options.length ? firstEmail : -1;
    });

    /** The prefix, if the people are all of what stands behind it: in `von:anna invoice ben`, Ben is no sender. */
    private get prefixOfPeople() {
        const {draft, foundBy} = this;
        if (!draft?.prefix || !foundBy) return null;
        const words = draft.text.split(/\s+/).filter((word) => word !== "").length;
        return words === foundBy.words ? draft.prefix : null;
    }

    /** The text or the caret in it changed. */
    edit(query: string, caret: number) {
        const isTyped = query !== this.query;
        if (!isTyped && caret === this.caret) return;

        this.query = query;
        this.caret = caret;
        if (isTyped) {
            this.selectedFilter = null;
            this.pickedOption = null;
            if (query.trim() === "") this.pickedMode = null;
        }
        this.search();
    }

    /** Takes [person] into the filters, in place of the words they were found by. */
    add(person: EmailParticipant, mode: PersonMode = this.mode) {
        const end = this.before.length;
        const start = this.prefixOfPeople?.start ?? startOfLastWords(this.before, this.foundBy?.words ?? 0);
        const rest = this.query.slice(0, start).trimEnd();
        const behind = this.query.slice(end).trimStart();
        // Somewhere to go on typing behind what was there before.
        this.query = rest === "" ? behind : `${rest} ${behind}`;
        this.caret = rest === "" ? 0 : rest.length + 1;

        const known = this.filters.findIndex((filter) => filter.person.id === person.id);
        if (known === -1) this.filters.push({person, mode});
        else this.filters[known].mode = mode;

        this.pickedMode = null;
        this.pickedOption = null;
        this.selectedFilter = null;
        this.search();
    }

    /** Back to nothing, the filters included. */
    clear() {
        this.filters = [];
        this.query = "";
        this.caret = 0;
        this.selectedFilter = null;
        this.pickedMode = null;
        this.pickedOption = null;
        this.search();
    }

    /** Takes a filter out. The one that moves up to its place is selected if it was. */
    remove(index: number) {
        this.filters.splice(index, 1);
        if (this.selectedFilter !== null) {
            this.selectedFilter = this.filters.length === 0 ? null : Math.min(index, this.filters.length - 1);
        }
        this.pickedOption = null;
        this.search();
    }

    setMode(index: number, mode: PersonMode) {
        this.filters[index].mode = mode;
        this.pickedOption = null;
        this.search();
    }

    highlight(option: SearchOption) {
        this.pickedOption = option.key;
    }

    /**
     * What [key] does to the search. Answers whether it did something, and the key is then not the
     * browser's any more. Opening a mail is left to the component: Enter on one answers false.
     */
    press(key: {key: string; shiftKey: boolean; atStart: boolean}): boolean {
        const option = this.options[this.highlighted];

        if (key.key === "ArrowDown" || key.key === "ArrowUp") {
            this.selectedFilter = null;
            const count = this.options.length;
            if (count > 0) {
                const step = key.key === "ArrowDown" ? 1 : -1;
                // From nowhere, down is the first one and up the last.
                const from = this.highlighted === -1 && step === -1 ? 0 : this.highlighted;
                this.pickedOption = this.options[(from + step + count) % count].key;
            }
            return true;
        }

        if (this.selectedFilter !== null) return this.pressOnFilter(key, this.selectedFilter);

        switch (key.key) {
            case "Tab":
                if (option?.kind !== "person") return false;
                // Picked with it, or the mode would stay with whoever is the default next.
                this.pickedOption = option.key;
                this.pickedMode = nextMode(this.mode, key.shiftKey ? -1 : 1);
                return true;
            case "Enter":
                if (option?.kind !== "person") return false;
                this.add(option.person);
                return true;
            case "ArrowLeft":
                if (!key.atStart || key.shiftKey || this.filters.length === 0) return false;
                this.selectedFilter = this.filters.length - 1;
                return true;
            case "Backspace":
                if (!key.atStart || this.filters.length === 0) return false;
                this.remove(this.filters.length - 1);
                return true;
            default:
                return false;
        }
    }

    private pressOnFilter(key: {key: string; shiftKey: boolean}, index: number): boolean {
        switch (key.key) {
            case "ArrowLeft":
                this.selectedFilter = Math.max(0, index - 1);
                return true;
            case "ArrowRight":
                // Behind the last one the text begins.
                this.selectedFilter = index + 1 < this.filters.length ? index + 1 : null;
                return true;
            case "Home":
                this.selectedFilter = 0;
                return true;
            case "End":
                this.selectedFilter = null;
                return false;
            case "Tab":
                this.setMode(index, nextMode(this.filters[index].mode, key.shiftKey ? -1 : 1));
                return true;
            case "Backspace":
            case "Delete":
                this.remove(index);
                return true;
            case "Enter":
            case "Escape":
                this.selectedFilter = null;
                return true;
            default:
                // Anything else is typed into the text, which [edit] hears about.
                return false;
        }
    }

    /** Searches for what stands there now. The old results stay until the new ones are there. */
    private search() {
        clearTimeout(this.timer);
        this.peopleRequest?.abort();
        if (this.answered !== this.asked) this.emailRequest?.abort();
        this.failed = false;

        if (this.isBlank) {
            this.results = [];
            this.answered = null;
        }
        this.timer = setTimeout(() => {
            void this.askForPeople();
            if (!this.isBlank && this.answered !== this.asked) void this.askForEmails();
        }, DEBOUNCE_MS);
    }

    private async askForEmails() {
        const request = (this.emailRequest = new AbortController());
        const asked = this.asked;
        try {
            const results = await findEmails(this.query.trim(), this.filters, request.signal);
            if (request.signal.aborted) return;
            this.results = results;
            this.answered = asked;
        } catch {
            if (request.signal.aborted) return;
            this.results = [];
            this.failed = true;
        }
    }

    private async askForPeople() {
        const {draft, before} = this;
        if (draft === null || this.foundBy?.before === before) return;

        const request = (this.peopleRequest = new AbortController());
        const found = await findPeople(draft.text, request.signal).catch(() => ({words: 0, people: []}));
        if (request.signal.aborted) return;
        this.foundPeople = found.people;
        this.foundBy = {before, words: found.words};
    }
}
