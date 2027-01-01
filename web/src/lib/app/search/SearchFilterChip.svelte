<!--
  A person or a label the search is narrowed down to, as it stands in the field.

  Nothing in here takes the focus: it stays in the input, whose arrow keys select a chip. What the
  keys do to a selected one the pointer does directly -- the mode changes on a click, the cross
  takes the chip out.
-->
<script lang="ts">
    import {_} from "svelte-i18n";
    import {TagIcon, XIcon} from "phosphor-svelte";
    import {OvermailCircularAvatar} from "$lib/components/avatar";
    import {displayName, spelledOut} from "$lib/app/mails/participants";
    import type {SearchFilter} from "$lib/app/search/searchFilters";

    let {
        filter,
        id,
        selected = false,
        onSelect,
        onNextMode,
        onRemove,
    }: {
        filter: SearchFilter;
        id?: string;
        selected?: boolean;
        /** Without the three it only shows the filter, for the search at rest. */
        onSelect?: () => void;
        onNextMode?: () => void;
        onRemove?: () => void;
    } = $props();

    let element: HTMLElement | undefined = $state();

    // The chips scroll in their field once they do not fit, and the selected one has to be seen.
    $effect(() => {
        if (selected) element?.scrollIntoView({block: "nearest", inline: "nearest"});
    });

    const name = $derived(filter.kind === "person" ? displayName(filter.person) : filter.label.name);
    const mode = $derived(filter.kind === "person" ? $_(`app.search.mode.${filter.mode}`) : null);
</script>

{#snippet subject()}
    {#if filter.kind === "person"}
        <OvermailCircularAvatar
                url={filter.person.avatarUrl}
                padding={filter.person.avatarPadding}
                {name}
                class="size-4"
                fallbackClass="text-[0.5rem]"
        />
    {:else}
        <TagIcon class="ms-1 size-3.5 shrink-0" weight="fill" color={filter.label.color} />
    {/if}
    <span class="max-w-40 truncate">{name}</span>
{/snippet}

<span
        bind:this={element}
        {id}
        title={filter.kind === "person" ? spelledOut(filter.person) : name}
        class={[
            "text-foreground flex h-6 shrink-0 items-center gap-1 rounded-full px-1 text-xs transition-colors",
            selected ? "bg-primary/20 ring-ring ring-1" : "bg-accent",
        ]}
>
    {#if onSelect}
        {#if mode !== null}
            <button
                    type="button"
                    tabindex="-1"
                    class="text-muted-foreground hover:text-foreground hover:bg-foreground/10 rounded-full px-1"
                    aria-label={$_("app.search.changeMode", {values: {mode, name}})}
                    onclick={onNextMode}
            >
                {mode}
            </button>
        {/if}
        <button type="button" tabindex="-1" class="flex items-center gap-1" onclick={onSelect}>
            {@render subject()}
        </button>
        <button
                type="button"
                tabindex="-1"
                class="text-muted-foreground hover:text-foreground hover:bg-foreground/10 rounded-full p-0.5"
                aria-label={$_("app.search.removeFilter", {values: {name}})}
                onclick={onRemove}
        >
            <XIcon class="size-3" />
        </button>
    {:else}
        {#if mode !== null}<span class="text-muted-foreground ps-1">{mode}</span>{/if}
        {@render subject()}
        <span class="w-0.5"></span>
    {/if}
</span>
