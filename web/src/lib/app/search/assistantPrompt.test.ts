import {expect, test} from "bun:test";
import {assistantPrompt} from "./assistantPrompt";
import type {SearchFilter} from "./searchFilters";

const TEXTS = {lead: "Search my mails", modes: {with: "From or to", from: "From", to: "To"}, labels: "Labels"};
const person = (id: string) => ({id, name: null, address: `${id}@x`, avatarUrl: null, avatarPadding: null});
const UNI = {id: "uni", name: "Uni", color: "#112233"};

/** The message as one reads it, a chip as its id. */
const read = (query: string, filters: SearchFilter[]) =>
    assistantPrompt(query, filters, TEXTS)
        .segments.map((segment) => {
            switch (segment.type) {
                case "text":
                    return segment.content;
                case "sender":
                    return `[${segment.sender.id}]`;
                case "label":
                    return `[${segment.label.id}]`;
                default:
                    return "?";
            }
        })
        .join("");

test("the text comes first, then a line per kind of filter", () => {
    expect(
        read(" invoice 2026 ", [
            {kind: "label", label: UNI},
            {kind: "person", person: person("anna"), mode: "from"},
            {kind: "person", person: person("ben"), mode: "with"},
            {kind: "person", person: person("cleo"), mode: "from"},
        ]),
    ).toBe("Search my mails: invoice 2026\nFrom or to: [ben]\nFrom: [anna] [cleo]\nLabels: [uni]");
});

test("either half may be missing", () => {
    expect(read("invoice", [])).toBe("Search my mails: invoice");
    expect(read("", [{kind: "label", label: UNI}])).toBe("Search my mails\nLabels: [uni]");
});

test("it says that it is a search", () => {
    expect(assistantPrompt("invoice", [], TEXTS).purpose).toBe("search");
});
