<!--
  The mail the search is on, beside the list: who, when and the mail itself, as a link to its page.

  It changes as fast as the pointer runs down the list, so nothing is shown before it is finished:
  the mail before stays until the next one is loaded and laid out, and the last few stay mounted,
  invisible, because a frame that is mounted again parses its mail again.
-->
<script lang="ts">
    import {untrack} from "svelte";
    import {_, locale} from "svelte-i18n";
    import {OvermailAvatar} from "$lib/components/avatar";
    import {Spinner} from "$lib/components/ui/spinner";
    import EmailBodyPreview from "$lib/app/mails/EmailBodyPreview.svelte";
    import {emailPath} from "$lib/app/mails/emailPath";
    import type {EmailSearchResult} from "$lib/app/search/emailSearch";
    import type {EmailBody} from "$lib/repository/EmailBodyRepository";
    import {useRepositories} from "$lib/repository/repositories";

    /** How long the search has to stay on a mail that is not here yet before it is fetched. */
    const DELAY_MS = 80;
    const MAX_MOUNTED = 6;

    let {
        email,
        onOpen,
    }: {
        email: EmailSearchResult;
        /** The link was followed, and does the navigating. */
        onOpen: () => void;
    } = $props();

    const {emailBody} = useRepositories();

    type Mounted = {email: EmailSearchResult; body: EmailBody; isReady: boolean};

    let mounted: Mounted[] = $state([]);
    let shownId: string | null = $state(null);

    $effect(() => {
        const next = email;

        const known = untrack(() => mounted.find((other) => other.email.id === next.id));
        if (known) {
            // The same mail found by another search has other words marked.
            known.email = next;
            return;
        }

        let isCurrent = true;
        const timer = setTimeout(async () => {
            // A body that cannot be fetched is none: the preview says so, and the link still works.
            const body = await emailBody.getBody(next.id).catch(() => ({text: null, html: null}));
            if (!isCurrent) return;
            mounted.push({email: next, body, isReady: false});
            if (mounted.length > MAX_MOUNTED) {
                const oldest = mounted.findIndex((other) => other.email.id !== shownId);
                mounted.splice(oldest, 1);
            }
        }, emailBody.peek(next.id) === null ? DELAY_MS : 0);

        return () => {
            isCurrent = false;
            clearTimeout(timer);
        };
    });

    $effect(() => {
        if (mounted.some((other) => other.email.id === email.id && other.isReady)) shownId = email.id;
    });

    const sentAt = $derived(
        new Intl.DateTimeFormat($locale ?? undefined, {dateStyle: "full", timeStyle: "short"}),
    );
</script>

<div class="relative h-full" aria-busy={shownId !== email.id}>
    {#each mounted as preview (preview.email.id)}
        {@const isShown = preview.email.id === shownId}
        {@const {from, subject, to, date} = preview.email}
        <a
                href={emailPath(preview.email.id, subject?.text)}
                tabindex="-1"
                inert={!isShown}
                class={["absolute inset-0 flex flex-col", !isShown && "invisible"]}
                onclick={(event) => {
                    if (!event.metaKey && !event.ctrlKey && !event.shiftKey) onOpen();
                }}
        >
            <span class="flex items-start gap-3 border-b p-4 text-sm">
                <OvermailAvatar size="lg" url={preview.email.avatarUrl} name={from.name?.text ?? from.address.text} />
                <span class="flex min-w-0 flex-1 flex-col">
                    <span class="line-clamp-2 text-base font-medium wrap-anywhere">
                        {subject?.text.trim() || $_("mails.noSubject")}
                    </span>
                    <span class="truncate">
                        {from.name?.text ?? from.address.text}
                        {#if from.name}<span class="text-muted-foreground">{from.address.text}</span>{/if}
                    </span>
                    {#if to.length > 0}
                        <span class="text-muted-foreground truncate text-xs">{$_("app.search.mode.to")}: {to.join(", ")}</span>
                    {/if}
                    <span class="text-muted-foreground text-xs">{sentAt.format(new Date(date))}</span>
                </span>
            </span>

            <!-- As wide as a mail is written for and no wider: the preview scales to its box, and
                 a large window would blow the mail up. -->
            <span class="flex min-h-0 flex-1 justify-center p-4">
                <EmailBodyPreview
                        body={preview.body}
                        magnifier={false}
                        active={isShown}
                        onReady={() => (preview.isReady = true)}
                        class="h-full w-full max-w-2xl rounded-md"
                />
            </span>
        </a>
    {/each}

    <!-- Late, like the one in the bar: most mails are there before it would show. -->
    <span
            aria-hidden="true"
            class={[
                "pointer-events-none absolute transition-opacity",
                shownId === null ? "inset-0 flex items-center justify-center" : "end-4 top-4",
                shownId !== email.id ? "opacity-100 delay-200" : "opacity-0",
            ]}
    >
        <Spinner class="text-muted-foreground size-4" />
    </span>
</div>
