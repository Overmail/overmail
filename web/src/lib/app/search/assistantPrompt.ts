import type {Prompt, PromptSegment} from "$lib/app/ai/composer/prompt";
import {PERSON_MODES, type PersonMode, type SearchFilter} from "$lib/app/search/searchFilters";

/** What the lines of the message are called, in the language of the ui. */
export type AssistantPromptTexts = {lead: string; modes: Record<PersonMode, string>; labels: string};

/**
 * A search as a message to the assistant: what was typed, and a line for every kind of filter with
 * the people and labels as the chips they are. It is shown in the chat like that; what the
 * assistant is to do with it the server adds, which [Prompt.purpose] tells it.
 */
export function assistantPrompt(query: string, filters: SearchFilter[], texts: AssistantPromptTexts): Prompt {
    const typed = query.trim();
    const segments: PromptSegment[] = [{type: "text", content: typed === "" ? texts.lead : `${texts.lead}: ${typed}`}];

    function addLine(name: string, chips: PromptSegment[]) {
        if (chips.length === 0) return;
        segments.push({type: "text", content: `\n${name}: `});
        chips.forEach((chip, index) => {
            if (index > 0) segments.push({type: "text", content: " "});
            segments.push(chip);
        });
    }

    for (const mode of PERSON_MODES) {
        addLine(texts.modes[mode], filters.flatMap((filter): PromptSegment[] =>
            filter.kind === "person" && filter.mode === mode ? [{type: "sender", sender: filter.person}] : [],
        ));
    }
    addLine(texts.labels, filters.flatMap((filter): PromptSegment[] =>
        filter.kind === "label" ? [{type: "label", label: filter.label}] : [],
    ));

    return {type: "normal", purpose: "search", segments};
}
