<!--
    Says which mail accounts are locked: their provider refused the sign-in, and nothing is
    imported until the user signs in there again. Renders nothing while there is none.
-->
<script lang="ts">
    import {_, locale} from "svelte-i18n";
    import {WarningCircleIcon} from "phosphor-svelte";
    import {page} from "$app/state";
    import {Button} from "$lib/components/ui/button";
    import {inboxLabel, type Inbox} from "$lib/repository/InboxRepository";
    import {oauthStartUrl} from "$lib/repository/InboxSetupRepository";
    import {useRepositories} from "$lib/repository/repositories";

    /** How often the accounts are read again: nothing announces that one was locked. */
    const REFRESH_INTERVAL = 60_000;

    const {inboxes} = useRepositories();

    let locked = $state<Inbox[]>([]);

    const settingsOpen = $derived(page.url.searchParams.has("settings"));

    /** What the locked accounts are called, as one enumeration: "A, B und C". */
    const accounts = $derived(
        new Intl.ListFormat($locale ?? "en", {type: "conjunction"}).format(locked.map(inboxLabel)),
    );

    /** Where a single locked account is signed in to again; null for several, which the settings list. */
    const signInUrl = $derived(
        locked.length === 1 && locked[0].oauthProvider ? oauthStartUrl(locked[0].oauthProvider) : null,
    );

    const settingsUrl = $derived.by(() => {
        const url = new URL(page.url);
        url.searchParams.set("settings", "email-accounts");
        return url.pathname + url.search;
    });

    $effect(() => {
        // Read again once the settings close, which is where an account is removed.
        if (settingsOpen) return;

        const controller = new AbortController();
        const load = () =>
            inboxes
                .list(controller.signal)
                .then((list) => (locked = list.filter((inbox) => inbox.requiresReauthentication)))
                .catch((error) => {
                    if (!controller.signal.aborted) console.error(error);
                });

        void load();
        const timer = setInterval(load, REFRESH_INTERVAL);

        return () => {
            clearInterval(timer);
            controller.abort();
        };
    });
</script>

{#if locked.length > 0}
    <div class="px-4 pt-4" role="status">
        <div
                class="bg-destructive/10 flex flex-row flex-wrap items-center justify-between gap-x-4 gap-y-2
                       rounded-2xl px-4 py-2.5 text-sm"
        >
            <div class="flex min-w-0 flex-row items-start gap-2">
                <WarningCircleIcon class="text-destructive mt-0.5 size-4 shrink-0"/>
                <span class="min-w-0 wrap-anywhere">
                    {$_("home.lockedInboxes.message", {values: {count: locked.length, accounts}})}
                </span>
            </div>
            <!-- The provider's sign-in is a redirect of the server's, so that one is a full page load. -->
            <Button
                    variant="outline"
                    size="xs"
                    href={signInUrl ?? settingsUrl}
                    data-sveltekit-reload={signInUrl === null ? undefined : true}
                    data-sveltekit-noscroll
            >
                {$_("home.lockedInboxes.fix")}
            </Button>
        </div>
    </div>
{/if}
