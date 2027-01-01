<script lang="ts">
    import OvermailAiChat from "$lib/app/ai/OvermailAiChat.svelte";
    import type {Prompt} from "$lib/app/ai/composer/prompt";

    let chat: ReturnType<typeof OvermailAiChat> | undefined = $state();

    /** See OvermailAiChat; the panel has to be open for it to be seen. */
    export function ask(prompt: Prompt) {
        chat?.ask(prompt);
    }
</script>

<OvermailAiChat bind:this={chat} />
