<!--
    What the mailbox is marked with: a row of swatches, shared by the setup dialog and the edit
    screen like the name next to it.

    A handful of presets cover what most people pick, "none" leaves it unmarked, and the last swatch
    opens the browser's own colour picker for anything else -- a custom colour shows in that swatch,
    so the choice stays visible without a ninth preset appearing out of nowhere.
-->
<script lang="ts">
    import * as Field from "$lib/components/ui/field";
    import {CheckIcon, EyedropperIcon, ProhibitIcon} from "phosphor-svelte";
    import type {NewEmailAccountViewModel} from "./NewEmailAccountViewModel.svelte.ts";
    import {INBOX_COLOR_PRESETS} from "./inboxColors";
    import {_} from "svelte-i18n";

    let {
        viewModel,
        labelled = true,
    }: {
        viewModel: NewEmailAccountViewModel,
        /** Whether the field brings its label. Off where a heading above it already says so. */
        labelled?: boolean,
    } = $props();

    const id = $props.id();

    const selected = $derived(viewModel.color?.toLowerCase() ?? null);
    const isCustom = $derived(selected !== null && !INBOX_COLOR_PRESETS.some((preset) => preset.hex === selected));

    const swatch =
        "relative flex size-7 shrink-0 cursor-pointer items-center justify-center rounded-full border " +
        "outline-none transition-shadow focus-visible:ring-ring/50 focus-visible:ring-[3px]";
    const ring = "ring-2 ring-offset-2 ring-offset-background ring-foreground";
</script>

<Field.Field class="max-w-sm">
    {#if labelled}
        <Field.Label id={"inbox-color-" + id}>{$_("settings.emailAccounts.color.label")}</Field.Label>
    {/if}
    <div
            role="radiogroup"
            aria-labelledby={labelled ? "inbox-color-" + id : undefined}
            aria-label={labelled ? undefined : $_("settings.emailAccounts.color.label")}
            class="flex flex-row flex-wrap items-center gap-2"
    >
        <button
                type="button"
                role="radio"
                aria-checked={selected === null}
                title={$_("settings.emailAccounts.color.none")}
                aria-label={$_("settings.emailAccounts.color.none")}
                class={[swatch, "border-input text-muted-foreground bg-background", selected === null && ring]}
                onclick={() => (viewModel.color = null)}
        >
            <ProhibitIcon class="size-4" />
        </button>

        {#each INBOX_COLOR_PRESETS as preset (preset.id)}
            {@const label = $_(`settings.emailAccounts.color.presets.${preset.id}`)}
            <button
                    type="button"
                    role="radio"
                    aria-checked={selected === preset.hex}
                    title={label}
                    aria-label={label}
                    class={[swatch, "border-transparent", selected === preset.hex && ring]}
                    style:background-color={preset.hex}
                    onclick={() => (viewModel.color = preset.hex)}
            >
                {#if selected === preset.hex}
                    <CheckIcon weight="bold" class="size-3.5 text-white" />
                {/if}
            </button>
        {/each}

        <!-- A label around the native input: clicking the swatch opens the browser's picker. -->
        <label
                title={$_("settings.emailAccounts.color.custom")}
                class={[
                    swatch,
                    "focus-within:ring-ring/50 focus-within:ring-[3px]",
                    isCustom ? "border-transparent" : "border-input bg-background text-muted-foreground border-dashed",
                    isCustom && ring,
                ]}
                style:background-color={isCustom ? selected : undefined}
        >
            {#if isCustom}
                <CheckIcon weight="bold" class="size-3.5 text-white" />
            {:else}
                <EyedropperIcon class="size-4" />
            {/if}
            <input
                    type="color"
                    role="radio"
                    aria-checked={isCustom}
                    aria-label={$_("settings.emailAccounts.color.custom")}
                    class="absolute inset-0 size-full cursor-pointer opacity-0"
                    value={selected ?? "#000000"}
                    oninput={(event) => (viewModel.color = event.currentTarget.value.toLowerCase())}
            />
        </label>
    </div>
</Field.Field>
