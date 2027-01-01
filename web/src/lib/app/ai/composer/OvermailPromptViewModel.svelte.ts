import type {Prompt, PromptSegment, PromptSender} from "$lib/app/ai/composer/prompt";
import {findEmails, type EmailSearchResult} from "$lib/app/search/emailSearch";
import {findSenders} from "$lib/app/senders/senderSearch";

export type SenderSearchResult = PromptSender & {emailCount: number};

export class OvermailPromptViewModel {
    prompt: Prompt = $state({
        segments: [],
        type: "normal",
    });

    isEmpty = $derived(
        this.prompt.segments.every((s) => s.type === "text" && s.content.trim() === "")
    );

    currentModel: {type: "result", model: string} | {type: "loading"} = $state({type: "loading"});

    constructor() {
        fetch("/api/webapp/ai/current-config")
            .then((response) => response.json())
            .then((data) => {
                this.currentModel = {type: "result", model: data.model_id};
            });
    }

    setSegments(segments: PromptSegment[]) {
        this.prompt.segments = segments;
    }

    /** The same search the sender filter picks from, see `senders/senderSearch`. */
    findSenders(query: string): Promise<SenderSearchResult[]> {
        return findSenders(query);
    }

    /** The same search the header has, see `search/emailSearch`. */
    findEmails(query: string): Promise<EmailSearchResult[]> {
        return findEmails(query).catch(() => []);
    }
}
