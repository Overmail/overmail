<!--
  A person the search can be narrowed down to. The highlighted one shows what they would be to the
  mails: Tab goes through the modes and Enter takes the one that is marked, a click takes the one
  it is on.
-->
<script lang="ts">
    import {_} from "svelte-i18n";
    import {OvermailCircularAvatar} from "$lib/components/avatar";
    import {displayName} from "$lib/app/mails/participants";
    import {PERSON_MODES, type PersonMode} from "$lib/app/search/searchFilters";
    import type {EmailParticipant} from "$lib/repository/EmailRepository.svelte";

    let {
        id,
        person,
        mode,
        highlighted,
        onHighlight,
        onAdd,
    }: {
        id: string;
        person: EmailParticipant;
        mode: PersonMode;
        highlighted: boolean;
        onHighlight: () => void;
        onAdd: (mode: PersonMode) => void;
    } = $props();
</script>

<!-- The keys are the input's, which keeps the focus; see EmailSearchViewModel. -->
<!-- svelte-ignore a11y_click_events_have_key_events -->
<div
        {id}
        role="option"
        tabindex="-1"
        aria-selected={highlighted}
        class={[
            "flex min-h-10 cursor-pointer items-center gap-3 rounded-2xl px-3 py-1.5 text-sm",
            highlighted && "bg-accent",
        ]}
        onpointermove={onHighlight}
        onclick={() => onAdd(mode)}
>
    <OvermailCircularAvatar
            url={person.avatarUrl}
            padding={person.avatarPadding}
            name={displayName(person)}
            class="size-6"
            fallbackClass="text-[0.6rem]"
    />
    <span class="min-w-0 flex-1 truncate">
        {displayName(person)}
        {#if person.name}<span class="text-muted-foreground text-xs">{person.address}</span>{/if}
    </span>

    {#if highlighted}
        <span class="bg-background/60 flex shrink-0 items-center rounded-full p-0.5 text-xs">
            {#each PERSON_MODES as choice (choice)}
                <button
                        type="button"
                        tabindex="-1"
                        class={[
                            "rounded-full px-2 py-0.5",
                            choice === mode
                                ? "bg-primary text-primary-foreground"
                                : "text-muted-foreground hover:text-foreground",
                        ]}
                        onclick={(event) => {
                            event.stopPropagation();
                            onAdd(choice);
                        }}
                >
                    {$_(`app.search.mode.${choice}`)}
                </button>
            {/each}
        </span>
        <kbd class="text-muted-foreground hidden shrink-0 text-xs md:inline" aria-hidden="true">Tab</kbd>
    {/if}
</div>
