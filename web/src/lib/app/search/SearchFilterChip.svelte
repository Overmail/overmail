<!--
  A person the search is narrowed down to, as it stands in the field.

  Nothing in here takes the focus: it stays in the input, whose arrow keys select a chip. What the
  keys do to a selected one the pointer does directly -- the mode changes on a click, the cross
  takes the chip out.
-->
<script lang="ts">
    import {_} from "svelte-i18n";
    import {XIcon} from "phosphor-svelte";
    import {OvermailCircularAvatar} from "$lib/components/avatar";
    import {displayName, spelledOut} from "$lib/app/mails/participants";
    import type {PersonFilter} from "$lib/app/search/peopleSearch";

    let {
        filter,
        id,
        selected = false,
        onSelect,
        onNextMode,
        onRemove,
    }: {
        filter: PersonFilter;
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

    const mode = $derived($_(`app.search.mode.${filter.mode}`));
</script>

{#snippet person()}
    <OvermailCircularAvatar
            url={filter.person.avatarUrl}
            padding={filter.person.avatarPadding}
            name={displayName(filter.person)}
            class="size-4"
            fallbackClass="text-[0.5rem]"
    />
    <span class="max-w-40 truncate">{displayName(filter.person)}</span>
{/snippet}

<span
        bind:this={element}
        {id}
        title={spelledOut(filter.person)}
        class={[
            "text-foreground flex h-6 shrink-0 items-center gap-1 rounded-full px-1 text-xs transition-colors",
            selected ? "bg-primary/20 ring-ring ring-1" : "bg-accent",
        ]}
>
    {#if onSelect}
        <button
                type="button"
                tabindex="-1"
                class="text-muted-foreground hover:text-foreground hover:bg-foreground/10 rounded-full px-1"
                aria-label={$_("app.search.changeMode", {values: {mode, name: displayName(filter.person)}})}
                onclick={onNextMode}
        >
            {mode}
        </button>
        <button type="button" tabindex="-1" class="flex items-center gap-1" onclick={onSelect}>
            {@render person()}
        </button>
        <button
                type="button"
                tabindex="-1"
                class="text-muted-foreground hover:text-foreground hover:bg-foreground/10 rounded-full p-0.5"
                aria-label={$_("app.search.removePerson", {values: {name: displayName(filter.person)}})}
                onclick={onRemove}
        >
            <XIcon class="size-3" />
        </button>
    {:else}
        <span class="text-muted-foreground ps-1">{mode}</span>
        {@render person()}
        <span class="w-0.5"></span>
    {/if}
</span>
