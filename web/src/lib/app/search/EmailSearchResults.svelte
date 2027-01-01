<!--
  What the search in the header found, as the listbox its input controls, and beside it the mail
  that is highlighted in there. The focus stays in the input, which also handles the keys.
-->
<script lang="ts">
    import {_, locale} from "svelte-i18n";
    import {SparkleIcon} from "phosphor-svelte";
    import {OvermailAvatar} from "$lib/components/avatar";
    import {cn, scrollIntoViewWithin} from "$lib/utils.js";
    import {emailPath} from "$lib/app/mails/emailPath";
    import LabelOption from "$lib/app/search/LabelOption.svelte";
    import EmailSearchPreview from "$lib/app/search/EmailSearchPreview.svelte";
    import PersonOption from "$lib/app/search/PersonOption.svelte";
    import MatchedText from "$lib/app/search/MatchedText.svelte";
    import {subjectKey, type PersonMode, type SearchSubject} from "$lib/app/search/searchFilters";
    import type {EmailSearchViewModel} from "$lib/app/search/EmailSearchViewModel.svelte";

    let {
        id,
        viewModel,
        onOpen,
        onAdd,
        onAsk,
    }: {
        id: string;
        viewModel: EmailSearchViewModel;
        /** A result was followed; the link itself does the navigating. */
        onOpen: () => void;
        onAdd: (subject: SearchSubject, mode?: PersonMode) => void;
        onAsk: () => void;
    } = $props();

    /** The `p-1` of the list, in pixels. */
    const LIST_PADDING = 4;

    let list: HTMLElement | undefined = $state();

    $effect(() => {
        const item = document.getElementById(`${id}-${viewModel.highlighted}`);
        if (!list || !item) return;
        // The first one brings the heading above it along.
        if (viewModel.highlighted === 0) list.scrollTop = 0;
        else scrollIntoViewWithin(item, list, LIST_PADDING);
    });

    /** Below this a preview leaves neither side the room it needs, and the list stays alone. */
    const MIN_WIDTH_WITH_PREVIEW = 720;

    /** The bar's, which the assistant beside the page takes from as well: no matter of the window. */
    let width = $state(0);
    const previewed = $derived(width >= MIN_WIDTH_WITH_PREVIEW ? viewModel.previewed : null);

    /** How many options stand above the mails. */
    const suggested = $derived(viewModel.people.length + viewModel.labels.length);

    const day = $derived(new Intl.DateTimeFormat($locale ?? undefined, {dateStyle: "medium"}));
</script>

{#snippet heading(text: string)}
    <div class="text-muted-foreground px-3 pt-2 pb-1 text-xs" aria-hidden="true">{text}</div>
{/snippet}

<!--
  Only the mails can be missing: people and labels are an offer, and none in a search is the usual
  case. While there are some, "no mails" would be said too early of a name that is half typed.
-->
{#snippet status()}
    <p class="text-muted-foreground px-3 py-2 text-sm" role="status">
        {#if viewModel.failed}
            {$_("app.search.failed")}
        {:else if viewModel.isFirstSearch}
            {$_("app.search.searching")}
        {:else}
            {$_("app.search.empty")}
        {/if}
    </p>
{/snippet}

<!-- With a preview the height is a fixed one: the two sides scroll for themselves, and the panel does
     not change its size with every mail or every key. Without one it is as high as the list. -->
<div
        bind:clientWidth={width}
        class={["flex", previewed ? "h-[min(40rem,calc(100svh-5rem))]" : "max-h-[min(32rem,70svh)]"]}
>
    <div
            bind:this={list}
            {id}
            role="listbox"
            aria-label={$_("app.search.results")}
            aria-busy={viewModel.isSearching}
            tabindex="-1"
            class={cn(
                "overflow-y-auto p-1 outline-none",
                previewed ? "h-full w-2/5 max-w-md min-w-80 shrink-0 border-e" : "max-h-full w-full",
            )}
    >
        {#if viewModel.people.length > 0}
            <div role="group" aria-label={$_("app.search.people")}>
                {@render heading($_("app.search.people"))}
                {#each viewModel.people as subject, index (subjectKey(subject))}
                    {#if subject.kind === "person"}
                        <PersonOption
                                id="{id}-{index}"
                                person={subject.person}
                                mode={viewModel.mode}
                                highlighted={index === viewModel.highlighted}
                                onHighlight={() => viewModel.highlight(viewModel.options[index])}
                                onAdd={(mode) => onAdd(subject, mode)}
                        />
                    {/if}
                {/each}
            </div>
        {/if}

        {#if viewModel.labels.length > 0}
            <div role="group" aria-label={$_("app.search.labels")}>
                {@render heading($_("app.search.labels"))}
                {#each viewModel.labels as subject, position (subjectKey(subject))}
                    {@const index = viewModel.people.length + position}
                    {#if subject.kind === "label"}
                        <LabelOption
                                id="{id}-{index}"
                                label={subject.label}
                                highlighted={index === viewModel.highlighted}
                                onHighlight={() => viewModel.highlight(viewModel.options[index])}
                                onAdd={() => onAdd(subject)}
                        />
                    {/if}
                {/each}
            </div>
        {/if}

        {#if suggested > 0 && viewModel.results.length > 0}
            {@render heading($_("app.search.emails"))}
        {/if}

        {#each viewModel.results as email, position (email.id)}
            {@const index = suggested + position}
            <!-- A link, so it opens in a new tab the way links do. Out of the tab order: the arrow
                 keys walk the list, and the input keeps the focus. -->
            <a
                    id="{id}-{index}"
                    href={emailPath(email.id, email.subject?.text)}
                    role="option"
                    tabindex="-1"
                    aria-selected={index === viewModel.highlighted}
                    class={cn(
                        "flex items-start gap-3 rounded-2xl px-3 py-2 text-sm",
                        index === viewModel.highlighted && "bg-accent",
                    )}
                    onpointermove={() => viewModel.highlight(viewModel.options[index])}
                    onclick={(event) => {
                        if (!event.metaKey && !event.ctrlKey && !event.shiftKey) onOpen();
                    }}
            >
                <OvermailAvatar
                        size="lg"
                        url={email.avatarUrl}
                        name={email.from.name?.text ?? email.from.address.text}
                />
                <span class="text-muted-foreground flex min-w-0 flex-1 flex-col gap-0.5">
                    <span class="flex items-baseline gap-2">
                        <span class="truncate"><MatchedText value={email.from.name ?? email.from.address} /></span>
                        <span class="ms-auto shrink-0 text-xs">{day.format(new Date(email.date))}</span>
                    </span>
                    <span class="text-foreground truncate">
                        {#if email.subject && email.subject.text.trim() !== ""}
                            <MatchedText value={email.subject} />
                        {:else}
                            {$_("mails.noSubject")}
                        {/if}
                    </span>
                    {#if email.excerpt}
                        <span class="line-clamp-2 text-xs break-words"><MatchedText value={email.excerpt} /></span>
                    {/if}
                    {#if email.missing.length > 0}
                        <span class="text-xs">
                            {$_("app.search.without")}
                            {#each email.missing as word (word)}<s>{word}</s>{/each}
                        </span>
                    {/if}
                </span>
            </a>
        {/each}

        {#if viewModel.results.length === 0 && (viewModel.failed || suggested === 0)}
            {@render status()}
        {/if}

        {#if !viewModel.isBlank}
            {@const index = viewModel.options.length - 1}
            <!-- svelte-ignore a11y_click_events_have_key_events -->
            <div
                    id="{id}-{index}"
                    role="option"
                    tabindex="-1"
                    aria-selected={index === viewModel.highlighted}
                    class={cn(
                        "flex min-h-10 cursor-pointer items-center gap-3 rounded-2xl px-3 py-1.5 text-sm",
                        index === viewModel.highlighted && "bg-accent",
                    )}
                    onpointermove={() => viewModel.highlight(viewModel.options[index])}
                    onclick={onAsk}
            >
                <span class="flex size-6 shrink-0 items-center justify-center">
                    <SparkleIcon class="text-primary size-4" weight="fill" />
                </span>
                {$_("app.search.assistant.ask")}
            </div>
        {/if}
    </div>

    {#if previewed}
        <div class="min-w-0 flex-1">
            <EmailSearchPreview email={previewed} {onOpen} />
        </div>
    {/if}
</div>
