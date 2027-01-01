<!--
  What the search in the header found, as the listbox its input controls: the focus stays in the
  input, which also handles the keys.
-->
<script lang="ts">
    import {_, locale} from "svelte-i18n";
    import {OvermailAvatar} from "$lib/components/avatar";
    import {cn, scrollIntoViewWithin} from "$lib/utils.js";
    import {emailPath} from "$lib/app/mails/emailPath";
    import MatchedText from "$lib/app/search/MatchedText.svelte";
    import type {EmailSearchViewModel} from "$lib/app/search/EmailSearchViewModel.svelte";

    let {
        id,
        viewModel,
        onOpen,
    }: {
        id: string;
        viewModel: EmailSearchViewModel;
        /** A result was followed; the link itself does the navigating. */
        onOpen: () => void;
    } = $props();

    let list: HTMLElement | undefined = $state();

    $effect(() => {
        const item = list?.children[viewModel.highlighted];
        if (list && item instanceof HTMLElement) scrollIntoViewWithin(item, list);
    });

    const day = $derived(new Intl.DateTimeFormat($locale ?? undefined, {dateStyle: "medium"}));
</script>

{#if viewModel.results.length === 0}
    <p class="text-muted-foreground px-4 py-3 text-sm" role="status">
        {#if viewModel.failed}
            {$_("app.search.failed")}
        {:else if viewModel.isSearching}
            {$_("app.search.searching")}
        {:else}
            {$_("app.search.empty")}
        {/if}
    </p>
{/if}

<div
        bind:this={list}
        {id}
        role="listbox"
        aria-label={$_("app.search.results")}
        aria-busy={viewModel.isSearching}
        class={cn("max-h-[min(32rem,70svh)] overflow-y-auto", viewModel.results.length > 0 && "p-1")}
>
    {#each viewModel.results as email, index (email.id)}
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
                onpointermove={() => (viewModel.highlighted = index)}
                onmousedown={(event) => event.preventDefault()}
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
</div>
