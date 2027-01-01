<script lang="ts">
    import {matchParts, type MatchableText} from "$lib/app/search/emailSearch";

    let {value}: {value: MatchableText} = $props();
</script>

{#each matchParts(value) as part, index (index)}{#if part.matched}<span class="text-foreground font-semibold">{part.text}</span>{:else}{part.text}{/if}{/each}
