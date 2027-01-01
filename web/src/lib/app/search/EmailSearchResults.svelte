<!--
  What the search in the header found, as the listbox its input controls: the focus stays in the
  input, which also handles the keys.
-->
<script lang="ts">
    import {_, locale} from "svelte-i18n";
    import {SparkleIcon} from "phosphor-svelte";
    import {OvermailAvatar} from "$lib/components/avatar";
    import {cn, scrollIntoViewWithin} from "$lib/utils.js";
    import {emailPath} from "$lib/app/mails/emailPath";
    import LabelOption from "$lib/app/search/LabelOption.svelte";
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

    let list: HTMLElement | undefined = $state();

    $effect(() => {
        const item = document.getElementById(`${id}-${viewModel.highlighted}`);
        if (list && item) scrollIntoViewWithin(item, list);
    });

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

<div
        bind:this={list}
        {id}
        role="listbox"
        aria-label={$_("app.search.results")}
        aria-busy={viewModel.isSearching}
        class={cn("max-h-[min(32rem,70svh)] overflow-y-auto", !viewModel.isBlank && "p-1")}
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

