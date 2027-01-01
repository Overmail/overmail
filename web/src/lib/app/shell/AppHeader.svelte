<script lang="ts">
    import * as Sidebar from "$lib/components/ui/sidebar";
    import {Separator} from "$lib/components/ui/separator";
    import {currentNavItem} from "$lib/app/shell/nav";
    import HeaderSearch from "$lib/app/shell/HeaderSearch.svelte";
    import type {Prompt} from "$lib/app/ai/composer/prompt";
    import type {HeaderCover, PageHeader} from "$lib/app/shell/pageHeader.svelte";
    import {page} from "$app/state";
    import {_} from "svelte-i18n";
    import {Button} from "$lib/components/ui/button";
    import {SidebarSimpleIcon} from "phosphor-svelte";

    let {
        header,
        sidebarOpen = $bindable(false),
        onAsk,
    }: {
        header: PageHeader,
        sidebarOpen: boolean,
        /** Hands a search over to the assistant. */
        onAsk: (prompt: Prompt) => void,
    } = $props();

    // Routes outside the menu -- none so far -- fall back to the product name over an empty bar.
    const item = $derived(currentNavItem(page.url));

    /** Whether the search is laid over the page; see HeaderSearch. */
    let searchRaised = $state(false);

    /**
     * The room the cover takes at the end of the bar, opened and closed with it.
     *
     * A transition rather than a CSS one on the box itself, running the cover's own duration and
     * easing: Svelte builds the keyframes for this the same way it builds them for the panel, so
     * the two are one movement instead of two curves that only agree at the ends. Anything hand
     * -rolled drifts -- of the curves CSS has a name for, the closest is a hundred pixels off the
     * panel's edge halfway through, and the nearest `cubic-bezier` still some eight.
     *
     * It also lands the same way on a page that opens with the panel already there: transitions
     * do not play on the first render, so neither of them slides in.
     */
    function makeRoom(_node: HTMLElement, cover: HeaderCover) {
        return {
            duration: cover.motion.durationMs,
            easing: cover.motion.easing,
            css: (t: number) => `width: ${t * cover.width}px`,
        };
    }
</script>

<!-- Sticky: the page is one scroll container, so without this the bar with the search and
     the assistant scrolls away with the greeting. Above what the pages stick themselves, and with
     a background of its own -- rows would otherwise run through it.

     Above the mail panel and the assistant as well while the search is out: it dims them along
     with the page, and its field runs over the mail panel. -->
<header
        class={[
            "sticky top-0 flex shrink-0 items-center gap-2 transition-[width,height] ease-linear h-12",
            searchRaised ? "z-60" : "bg-background z-30",
        ]}
>
    <!-- Raised, the bar's own background would wipe out the top of the mail panel, so it ends
         where the panel starts. -->
    {#if searchRaised}
        <div
                aria-hidden="true"
                class="bg-background absolute inset-y-0 start-0 -z-10"
                style:inset-inline-end="{header.coveredEnd.present ? header.coveredEnd.width : 0}px"
        ></div>
    {/if}
    <div class="flex w-full items-center gap-1 px-4 lg:gap-2 lg:px-6">
        <!-- Only where the sidebar is a sheet over the page: there this is the one way to it.
             Beside the page it folds itself, from a button of its own. -->
        <Sidebar.Trigger class="-ms-1 md:hidden" />
        <Separator orientation="vertical" class="mx-2 data-[orientation=vertical]:h-4 md:hidden" />
        <!-- Not shown, the sidebar already says where one is; a screen reader still gets the
             page's heading. -->
        <h1 class="sr-only">{item ? $_(item.key) : $_('app.name')}</h1>
        <!-- Shares the free room with the `ms-auto` of the controls, so the search sits in the
             middle of what they leave of the bar. -->
        <div class="ms-auto flex max-w-md min-w-8 flex-1">
            <HeaderSearch bind:raised={searchRaised} restoreFocus={header.restoreFocus} {onAsk} />
        </div>
        <!-- The controls and the room next to them are one item of the bar, not two: the bar
             sets a gap between its items, and a second item appearing would step them over by it
             the moment the panel opens on top of the movement below. -->
        <div class="ms-auto flex items-center">
            <div class="flex items-center gap-2">
                {@render header.actions?.()}

                <Button
                        size="icon-sm"
                        variant={sidebarOpen ? "secondary" : "ghost"}
                        onclick={() => sidebarOpen = !sidebarOpen}
                >
                    <SidebarSimpleIcon class="rotate-180" />
                </Button>
            </div>

            <!-- What keeps the controls beside it out from under whatever the page has laid over
                 this end of the bar: the mail panel is fixed and paints across the header rather
                 than pushing it aside, and the trigger under it would be neither visible nor
                 clickable. A box rather than a margin, so the end of the bar is the end of the
                 bar in both writing directions. -->
            {#if header.coveredEnd.present}
                <div
                        aria-hidden="true"
                        class="shrink-0"
                        style:width="{header.coveredEnd.width}px"
                        transition:makeRoom={header.coveredEnd}
                ></div>
            {/if}
        </div>
    </div>
</header>
