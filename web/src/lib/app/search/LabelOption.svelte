<!-- A label the search can be narrowed down to; the counterpart of PersonOption, without modes. -->
<script lang="ts">
    import {TagIcon} from "phosphor-svelte";
    import type {PickedLabel} from "$lib/app/labels/labelSearch";

    let {
        id,
        label,
        highlighted,
        onHighlight,
        onAdd,
    }: {
        id: string;
        label: PickedLabel;
        highlighted: boolean;
        onHighlight: () => void;
        onAdd: () => void;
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
        onclick={onAdd}
>
    <!-- As wide as the avatars above, so the names line up. -->
    <span class="flex size-6 shrink-0 items-center justify-center">
        <TagIcon class="size-4" weight="fill" color={label.color} />
    </span>
    <span class="min-w-0 flex-1 truncate">{label.name}</span>
</div>
