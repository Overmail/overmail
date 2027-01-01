import {findEmails, type EmailSearchResult} from "$lib/app/search/emailSearch";
import {
    NO_SUGGESTIONS,
    filterDraft,
    findSuggestions,
    nextMode,
    startOfLastWords,
    subjectKey,
    type FilterPrefix,
    type PersonMode,
    type SearchFilter,
    type SearchSubject,
    type Suggested,
    type Suggestions,
} from "$lib/app/search/searchFilters";

/** How long the typing has to pause before it is searched for. */
const DEBOUNCE_MS = 150;

/** One line of what is offered: something to narrow the search down to, a mail, or to ask the assistant. */
export type SearchOption =
    | {kind: "filter"; key: string; subject: SearchSubject}
    | {kind: "email"; key: string; email: EmailSearchResult}
    | {kind: "assistant"; key: "assistant"};

/**
 * The header's search: people and labels as filters, text behind them, and what the two find.
 *
 * Everything the keyboard does is in here and the component only hands the keys over. The focus
 * never leaves the input -- [selectedFilter] is a filter the keys are about, not one in focus.
 */
export class EmailSearchViewModel {
    filters: SearchFilter[] = $state([]);
    query = $state("");
    /** Where in [query] the caret is; what stands in front of it is what filters are looked for with. */
    caret = $state(0);

    /** The filter the arrow keys are on, null while they are in the text. */
    selectedFilter: number | null = $state(null);

    results: EmailSearchResult[] = $state([]);
    private found: Suggestions = $state(NO_SUGGESTIONS);
    /** The text in front of the caret that [found] is about, null before the first answer. */
    private foundBy: string | null = $state(null);

    /** The mode picked for the person about to be added, null while the prefix or the default decides. */
    private pickedMode: PersonMode | null = $state(null);

    /** The option the arrow keys or the pointer went to, null until they did. */
    private pickedOption: string | null = $state(null);

    /** The mail the arrow keys or the pointer were on last, see [previewed]. */
    private lastEmail: string | null = $state(null);

    /** What was answered last, with [results] or by [failed]; null before the first answer. */
    private answered: string | null = $state(null);
    failed = $state(false);

    private timer: ReturnType<typeof setTimeout> | undefined;
    private emailRequest: AbortController | undefined;
    private suggestionsRequest: AbortController | undefined;

    readonly isBlank = $derived(this.query.trim() === "" && this.filters.length === 0);

    private readonly before = $derived(this.query.slice(0, this.caret));
    private readonly draft = $derived(filterDraft(this.before));

    /** Identifies a search, to tell an answer to this one from an answer to the one before. */
    private readonly asked = $derived(
        JSON.stringify([this.query.trim(), this.filters.map((filter) => [subjectKey(filter), filter.kind === "person" ? filter.mode : null])]),
    );

    /** Whether what is shown is still about something typed before. */
    readonly isSearching = $derived(!this.isBlank && this.answered !== this.asked);

    /** Whether there is nothing to show yet, not even something typed before. */
    readonly isFirstSearch = $derived(this.isSearching && this.answered === null);

    /** What [found] is about, which while the next answer is on its way is not [draft]. */
    private readonly foundDraft = $derived(this.foundBy === null ? null : filterDraft(this.foundBy));

    /**
     * Whom to offer, and which labels. Like the mails they stay until the next ones are there, or
     * the list would jump with every key.
     */
    readonly people: SearchSubject[] = $derived(this.offered("person", this.found.people));
    readonly labels: SearchSubject[] = $derived(this.offered("label", this.found.labels));

    readonly mode: PersonMode = $derived.by(() => {
        const prefix = this.prefixOf(this.found.people);
        return this.pickedMode ?? (prefix?.kind === "person" ? prefix.mode : "with");
    });

    readonly options: SearchOption[] = $derived([
        ...[...this.people, ...this.labels].map((subject) => ({
            kind: "filter" as const,
            key: subjectKey(subject),
            subject,
        })),
        ...this.results.map((email) => ({kind: "email" as const, key: `email-${email.id}`, email})),
        // Always the last one, for when nothing above it is what was meant.
        ...(this.isBlank ? [] : [{kind: "assistant" as const, key: "assistant" as const}]),
    ]);

    /**
     * The option Enter takes. Until one was picked that is the best mail -- a name in a search is
     * a word like any other -- but the first filter where a prefix asks for one or there is
     * no mail. The assistant is it once a search has come back with nothing at all.
     */
    readonly highlighted: number = $derived.by(() => {
        const picked = this.options.findIndex((option) => option.key === this.pickedOption);
        if (picked !== -1) return picked;
        if (this.options.length === 0) return -1;
        const firstEmail = this.people.length + this.labels.length;
        const isAskedFor =
            (this.people.length > 0 && this.prefixOf(this.found.people) !== null) ||
            (this.labels.length > 0 && this.prefixOf(this.found.labels) !== null);
        const isAlone = this.results.length === 0 && !this.isFirstSearch;
        if (firstEmail > 0 && (isAskedFor || isAlone)) return 0;
        if (this.results.length > 0) return firstEmail;
        return isAlone && !this.isSearching ? this.options.length - 1 : -1;
    });

    /**
     * The mail to show beside the list: the highlighted one, and while a person, a label or the
     * assistant is highlighted the one before that, or the preview would come and go on the way.
     */
    readonly previewed: EmailSearchResult | null = $derived.by(() => {
        const option = this.options[this.highlighted];
        if (option?.kind === "email") return option.email;
        return this.results.find((email) => email.id === this.lastEmail) ?? this.results[0] ?? null;
    });

    /** The prefix, if [found] is all of what stands behind it: in `von:anna invoice ben`, Ben is no sender. */
    private prefixOf(found: Suggested): FilterPrefix | null {
        if (!this.foundDraft?.prefix) return null;
        const words = this.foundDraft.text.split(/\s+/).filter((word) => word !== "").length;
        return words === found.words ? this.foundDraft.prefix : null;
    }

    /** What of [found] to offer: nothing behind a prefix that asks for the other kind. */
    private offered(kind: SearchSubject["kind"], found: Suggested): SearchSubject[] {
        if (this.foundBy === null) return [];
        const prefix = this.prefixOf(found);
        return prefix === null || prefix.kind === kind ? found.subjects : [];
    }

    /**
     * Where in [query] the words are that [found] was found by. The text may have gone on since:
     * whoever was offered for "an" is taken in place of the "ann" it is by now, but not of what
     * was typed behind that. Nothing of it when it has become another text altogether.
     */
    private placeOf(found: Suggested): [start: number, end: number] {
        const {before} = this;
        const foundBy = this.foundBy ?? "";
        const start = this.prefixOf(found)?.start ?? startOfLastWords(foundBy, found.words);

        if (before.startsWith(foundBy)) {
            const rest = before.slice(foundBy.length);
            const wordGoesOn = /\S$/.test(foundBy) ? rest.search(/\s|$/) : 0;
            return [start, foundBy.length + wordGoesOn];
        }
        if (foundBy.startsWith(before)) return [Math.min(start, before.length), before.length];
        return [before.length, before.length];
    }

    private forgetSuggestions() {
        this.found = NO_SUGGESTIONS;
        this.foundBy = null;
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

    /** Takes [subject] into the filters, in place of the words it was found by. */
    add(subject: SearchSubject, mode: PersonMode = this.mode) {
        const found = subject.kind === "person" ? this.found.people : this.found.labels;
        const [start, end] = this.placeOf(found);
        const rest = this.query.slice(0, start).trimEnd();
        const behind = this.query.slice(end).trimStart();
        // Somewhere to go on typing behind what was there before.
        this.query = rest === "" ? behind : `${rest} ${behind}`;
        this.caret = rest === "" ? 0 : rest.length + 1;

        const filter: SearchFilter = subject.kind === "person" ? {...subject, mode} : subject;
        const known = this.filters.findIndex((other) => subjectKey(other) === subjectKey(filter));
        if (known === -1) this.filters.push(filter);
        else this.filters[known] = filter;

        this.pickedMode = null;
        this.pickedOption = null;
        this.selectedFilter = null;
        // The words they were offered for are gone.
        this.forgetSuggestions();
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

    /** Goes on to the next mode, or back. A label has none. */
    changeMode(index: number, step: 1 | -1) {
        const filter = this.filters[index];
        if (filter.kind !== "person") return;
        filter.mode = nextMode(filter.mode, step);
        this.pickedOption = null;
        this.search();
    }

    highlight(option: SearchOption) {
        this.pickedOption = option.key;
        if (option.kind === "email") this.lastEmail = option.email.id;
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
                this.highlight(this.options[(from + step + count) % count]);
            }
            return true;
        }

        if (this.selectedFilter !== null) return this.pressOnFilter(key, this.selectedFilter);

        switch (key.key) {
            case "Tab":
                if (option?.kind !== "filter") return false;
                // A label has no modes, but leaving the search from in here would be a surprise.
                if (option.subject.kind === "label") return true;
                // Picked with it, or the mode would stay with whoever is the default next.
                this.pickedOption = option.key;
                this.pickedMode = nextMode(this.mode, key.shiftKey ? -1 : 1);
                return true;
            case "Enter":
                if (option?.kind !== "filter") return false;
                this.add(option.subject);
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
                this.changeMode(index, key.shiftKey ? -1 : 1);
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
        this.suggestionsRequest?.abort();
        if (this.answered !== this.asked) this.emailRequest?.abort();

        if (this.draft === null) this.forgetSuggestions();
        if (this.isBlank) {
            this.results = [];
            this.answered = null;
            this.failed = false;
        }
        this.timer = setTimeout(() => {
            void this.askForSuggestions();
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
            this.failed = false;
        } catch {
            if (request.signal.aborted) return;
            this.results = [];
            this.failed = true;
        }
        this.answered = asked;
    }

    private async askForSuggestions() {
        const {draft, before} = this;
        if (draft === null || this.foundBy === before) return;

        const request = (this.suggestionsRequest = new AbortController());
        const found = await findSuggestions(draft.text, request.signal).catch(() => NO_SUGGESTIONS);
        if (request.signal.aborted) return;
        this.found = found;
        this.foundBy = before;
    }
}
