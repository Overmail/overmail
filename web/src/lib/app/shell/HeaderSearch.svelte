<script lang="ts">
    import {createHotkey, createHotkeyAttachment} from "@tanstack/svelte-hotkeys";
    import {goto} from "$app/navigation";
    import {flushSync, tick} from "svelte";
    import {cubicOut} from "svelte/easing";
    import {fade} from "svelte/transition";
    import {MagnifyingGlassIcon, XIcon} from "phosphor-svelte";
    import {_} from "svelte-i18n";
    import {Spinner} from "$lib/components/ui/spinner";
    import type {Prompt} from "$lib/app/ai/composer/prompt";
    import {assistantPrompt} from "$lib/app/search/assistantPrompt";
    import {emailPath} from "$lib/app/mails/emailPath";
    import EmailSearchResults from "$lib/app/search/EmailSearchResults.svelte";
    import SearchFilterChip from "$lib/app/search/SearchFilterChip.svelte";
    import {subjectKey} from "$lib/app/search/searchFilters";
    import {EmailSearchViewModel} from "$lib/app/search/EmailSearchViewModel.svelte";

    const DURATION_MS = 200;

    let {
        raised = $bindable(false),
        restoreFocus = null,
        onAsk,
    }: {
        /**
         * Whether the field is laid over the page, its way in and out included. The bar has to
         * stand above everything else for that long, see AppHeader.
         */
        raised?: boolean;
        /** Where the keyboard goes once the search closes; without it, back to the button. */
        restoreFocus?: (() => void) | null;
        /** Opens the assistant on a search it is handed. */
        onAsk: (prompt: Prompt) => void;
    } = $props();

    let open = $state(false);
    /** What is typed and what it found; both stay when the field closes. */
    const search = new EmailSearchViewModel();
    const resultsId = $props.id();

    let trigger: HTMLButtonElement | undefined = $state();
    let input: HTMLInputElement | undefined = $state();

    function show() {
        // Flushed, so the input is there to be focused within the click itself: a phone only
        // brings up its keyboard for a focus that happens in the gesture.
        flushSync(() => {
            raised = true;
            open = true;
        });
        input?.focus();
        input?.setSelectionRange(search.caret, search.caret);
    }

    function close() {
        open = false;
        search.selectedFilter = null;
        if (restoreFocus) restoreFocus();
        else trigger?.focus();
    }

    /**
     * A mail was opened: the field goes, and the focus with it to the page that comes -- unlike
     * [close], which hands it back to where it was.
     */
    function leave() {
        open = false;
        input?.blur();
    }

    /** Gives the search to the assistant, which takes the focus along into its panel. */
    function askAssistant() {
        const prompt = assistantPrompt(search.query, $state.snapshot(search.filters), {
            lead: $_("app.search.assistant.lead"),
            modes: {
                with: $_("app.search.assistant.with"),
                from: $_("app.search.mode.from"),
                to: $_("app.search.mode.to"),
            },
            labels: $_("app.search.labels"),
        });
        leave();
        onAsk(prompt);
    }

    /** What was typed, and where the caret went with it. */
    function readInput() {
        if (input) search.edit(input.value, input.selectionStart ?? input.value.length);
    }

    /**
     * Back into the input after something changed the search around it. A changed value leaves the
     * caret at the end, which is not where it was when a name was taken out of the middle.
     */
    async function putCaret() {
        await tick();
        input?.focus();
        if (input && input.selectionStart !== search.caret) input.setSelectionRange(search.caret, search.caret);
    }

    /** Runs [change] and goes on typing: for everything the pointer does to the search. */
    function withPointer(change: () => void) {
        change();
        void putCaret();
    }

    function onkeydown(event: KeyboardEvent & {currentTarget: HTMLInputElement}) {
        // Enter and the arrows also pick a suggestion of an input method; those are not ours.
        if (event.isComposing) return;

        // Escape is [closeOnEscape]'s, and with a modifier a key is a shortcut of the browser.
        if (event.key === "Escape" || event.metaKey || event.ctrlKey || event.altKey) return;

        const {selectionStart, selectionEnd} = event.currentTarget;
        // Held down to clear the text, Backspace stops there: a filter takes a press of its own.
        if (event.key === "Backspace" && event.repeat && selectionEnd === 0) return;

        if (search.press({key: event.key, shiftKey: event.shiftKey, atStart: selectionStart === 0 && selectionEnd === 0})) {
            event.preventDefault();
            void putCaret();
        } else if (event.key === "Enter") {
            const option = search.options[search.highlighted];
            if (option?.kind === "assistant") {
                event.preventDefault();
                askAssistant();
                return;
            }
            // While it is searching, the highlighted mail is still an answer to something else.
            if (option?.kind !== "email" || search.isSearching) return;
            const {email} = option;
            event.preventDefault();
            void goto(emailPath(email.id, email.subject?.text));
            leave();
        }
    }

    /** What has the keyboard to itself while it is open. */
    const OVERLAYS = ["dialog", "alert-dialog", "sheet", "dropdown-menu", "popover", "select"]
        .map((name) => `[data-slot=${name}-content]`)
        .join(", ");

    function showFromKeyboard(event: KeyboardEvent) {
        // The library falls back to the physical key, and where a US keyboard has its slash a
        // German one has the hyphen. Only the character counts here.
        if (event.key !== "/") return;
        if (document.querySelector(OVERLAYS) !== null) return;

        // Or the slash that opened the field would be the first thing in it.
        event.preventDefault();
        show();
    }

    // Left to the callback, which may yet decide that the key was not meant for the search.
    const slashOptions = () => ({
        enabled: !open,
        ignoreInputs: true,
        preventDefault: false,
        stopPropagation: false,
    });

    // Twice, because shift has to match as well: the slash is a key of its own on a US keyboard
    // and Shift+7 on a German one.
    createHotkey("/", showFromKeyboard, slashOptions);
    createHotkey({key: "/", shift: true}, showFromKeyboard, slashOptions);

    // On the input rather than on the document: it gets the key first and keeps it, so the open
    // mail, which closes on Escape too, does not go along with the search.
    const closeOnEscape = createHotkeyAttachment("Escape", (event) => {
        // Escape also ends the composition of an input method; that one is not ours.
        if (event.isComposing) return;
        // A selected filter is let go of first.
        if (!search.press({key: "Escape", shiftKey: false, atStart: false})) close();
    });

    /**
     * The focus stays in the input whatever the pointer presses around it. Not for the input
     * itself, where pressing is what places the caret.
     */
    function keepFocus(event: MouseEvent) {
        if (event.target !== input) event.preventDefault();
    }

    /** What a screen reader says the keys are on: a selected filter, or else the highlighted option. */
    const activeDescendant = $derived(
        search.selectedFilter !== null
            ? `${resultsId}-filter-${search.selectedFilter}`
            : search.highlighted >= 0
              ? `${resultsId}-${search.highlighted}`
              : undefined,
    );

    /** Tabbing out closes; another window taking the focus has no related target and does not. */
    function onfocusout(event: FocusEvent & {currentTarget: HTMLElement}) {
        const next = event.relatedTarget as Node | null;
        if (next !== null && !event.currentTarget.contains(next)) open = false;
    }

    /**
     * From the box of the button to the full width of the bar, and back.
     *
     * Measured against the parent, which does not move, because the field itself is in the
     * middle of this very movement when it is closed early.
     */
    function grow(node: HTMLElement) {
        if (!trigger || window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
            return {duration: 0};
        }

        const from = trigger.getBoundingClientRect();
        const to = node.parentElement!.getBoundingClientRect();
        const left = from.left - to.left;
        const right = to.right - from.right;

        return {
            duration: DURATION_MS,
            easing: cubicOut,
            css: (_t: number, u: number) => `margin-left: ${u * left}px; margin-right: ${u * right}px`,
        };
    }
</script>

<!--
  The search at rest: a button that looks like the input it turns into.

  No breakpoint for narrow bars: the text truncates until only the icon is left, whatever it is
  that takes the room -- the window, the assistant or an open mail.

  Only see-through while the field is out, not gone: it holds the place the field returns to.
-->
<button
        bind:this={trigger}
        type="button"
        class={[
            "bg-input/50 text-muted-foreground hover:bg-input/70 focus-visible:border-ring focus-visible:ring-ring/30 flex h-8 max-w-md min-w-8 flex-1 cursor-text items-center gap-2 overflow-hidden rounded-3xl border border-transparent px-[7px] text-base outline-none transition-[color,box-shadow,background-color] focus-visible:ring-3 md:text-sm",
            raised && "opacity-0",
        ]}
        aria-label={$_("app.search.placeholder")}
        aria-expanded={open}
        aria-keyshortcuts="/"
        onclick={show}
>
    <MagnifyingGlassIcon class="size-4 shrink-0" />
    {#each search.filters as filter (subjectKey(filter))}
        <SearchFilterChip {filter} />
    {/each}
    <span class={["truncate", search.query && "text-foreground"]}>{search.query || (search.filters.length === 0 ? $_("app.search.placeholder") : "")}</span>
</button>

{#if open}
    <!-- Escape does the same for the keyboard. -->
    <div
            role="presentation"
            class="fixed inset-0 z-10 bg-black/30"
            transition:fade={{duration: DURATION_MS}}
            onclick={close}
    ></div>

    <!-- Against the header, which is the nearest positioned box; the insets are the bar's own
         padding. -->
    <div class="absolute inset-x-4 top-2 z-20 lg:inset-x-6" role="search" {onfocusout}>
        <!-- Two backgrounds: the input's is translucent, and the bar would show through it. -->
        <div
                class="bg-background rounded-3xl"
                transition:grow
                onoutroend={() => (raised = false)}
        >
            <div
                    class="bg-input/50 focus-within:border-ring focus-within:ring-ring/30 flex h-8 items-center gap-2 overflow-hidden rounded-3xl border border-transparent px-[7px] transition-[box-shadow,border-color] focus-within:ring-3"
            >
                <MagnifyingGlassIcon class="text-muted-foreground size-4 shrink-0" />
                <!-- Scrolls instead of wrapping: the bar is one line high. -->
                <!-- svelte-ignore a11y_no_static_element_interactions -->
                <div
                        class="flex h-full min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]"
                        onmousedown={keepFocus}
                >
                    {#each search.filters as filter, index (subjectKey(filter))}
                        <SearchFilterChip
                                id="{resultsId}-filter-{index}"
                                {filter}
                                selected={index === search.selectedFilter}
                                onSelect={() => withPointer(() => (search.selectedFilter = index))}
                                onNextMode={() => withPointer(() => search.changeMode(index, 1))}
                                onRemove={() => withPointer(() => search.remove(index))}
                        />
                    {/each}
                    <input
                            bind:this={input}
                            value={search.query}
                            oninput={readInput}
                            onkeyup={readInput}
                            onclick={() => {
                                search.selectedFilter = null;
                                readInput();
                            }}
                            {onkeydown}
                            role="combobox"
                            aria-autocomplete="list"
                            aria-expanded={!search.isBlank}
                            aria-controls={resultsId}
                            aria-activedescendant={activeDescendant}
                            type="search"
                            autocomplete="off"
                            class={[
                                "placeholder:text-muted-foreground h-full min-w-24 flex-1 bg-transparent text-base outline-none md:text-sm [&::-webkit-search-cancel-button]:appearance-none",
                                // The keys are on a filter then, and a blinking caret would say otherwise.
                                search.selectedFilter !== null && "caret-transparent",
                            ]}
                            placeholder={search.filters.length === 0 ? $_("app.search.placeholder") : ""}
                            aria-label={$_("app.search.placeholder")}
                            {@attach closeOnEscape}
                    />
                </div>
                <!-- Always there, so nothing moves when it shows; and late, so a quick answer does not
                     make it blink with every key. -->
                <span
                        aria-hidden="true"
                        class={[
                            "shrink-0 transition-opacity",
                            search.isSearching ? "opacity-100 delay-150" : "opacity-0",
                        ]}
                >
                    <Spinner class="text-muted-foreground size-4" />
                </span>
                {#if !search.isBlank}
                    <button
                            type="button"
                            tabindex="-1"
                            class="text-muted-foreground hover:text-foreground shrink-0 rounded-full"
                            aria-label={$_("app.search.clear")}
                            onmousedown={keepFocus}
                            onclick={() => withPointer(() => search.clear())}
                    >
                        <XIcon class="size-4" />
                    </button>
                {/if}
            </div>
        </div>

        {#if !search.isBlank}
            <!-- svelte-ignore a11y_no_static_element_interactions -->
            <div
                    onmousedown={keepFocus}
                    class="bg-popover text-popover-foreground ring-foreground/10 mt-2 overflow-hidden rounded-3xl shadow-lg ring-1"
                    transition:fade|global={{duration: DURATION_MS / 2}}
            >
                <EmailSearchResults
                        id={resultsId}
                        viewModel={search}
                        onOpen={leave}
                        onAsk={askAssistant}
                        onAdd={(subject, mode) => withPointer(() => search.add(subject, mode))}
                />
            </div>
        {/if}
    </div>
{/if}
