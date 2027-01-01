import {findEmails, type EmailSearchResult} from "$lib/app/search/emailSearch";

/** How long the typing has to pause before it is searched for. */
const DEBOUNCE_MS = 150;

/** What the header's search has found for what is typed in it. */
export class EmailSearchViewModel {
    query = $state("");
    results: EmailSearchResult[] = $state([]);
    /** Which result Enter opens. */
    highlighted = $state(0);

    /** The query [results] answer, null before the first answer. */
    private answered: string | null = $state(null);
    failed = $state(false);

    private timer: ReturnType<typeof setTimeout> | undefined;
    private request: AbortController | undefined;

    readonly isBlank = $derived(this.query.trim() === "");

    /** Whether what is shown is still about something typed before. */
    readonly isSearching = $derived(!this.isBlank && !this.failed && this.answered !== this.query.trim());

    /** Searches for [query] as it stands now. The old results stay until the new ones are there. */
    search() {
        clearTimeout(this.timer);
        this.request?.abort();
        this.failed = false;

        if (this.isBlank) {
            this.results = [];
            this.answered = null;
            return;
        }
        this.timer = setTimeout(() => void this.ask(this.query.trim()), DEBOUNCE_MS);
    }

    /** Moves the highlight by [step], around the ends. */
    move(step: 1 | -1) {
        const count = this.results.length;
        if (count > 0) this.highlighted = (this.highlighted + step + count) % count;
    }

    private async ask(query: string) {
        const request = (this.request = new AbortController());
        try {
            const results = await findEmails(query, request.signal);
            if (request.signal.aborted) return;
            this.results = results;
            this.highlighted = 0;
            this.answered = query;
        } catch {
            if (request.signal.aborted) return;
            this.results = [];
            this.failed = true;
        }
    }
}
