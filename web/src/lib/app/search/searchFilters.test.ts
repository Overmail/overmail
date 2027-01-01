import {expect, test} from "bun:test";
import {filterDraft, nextMode, startOfLastWords} from "./searchFilters";

test("a prefix says what the person is, and the last one counts", () => {
    expect(filterDraft("von:anna")).toEqual({text: "anna", prefix: {kind: "person", mode: "from", start: 0}});
    expect(filterDraft("plan To: ben a")).toEqual({text: "ben a", prefix: {kind: "person", mode: "to", start: 5}});
    expect(filterDraft("von:anna an:b")).toEqual({text: "b", prefix: {kind: "person", mode: "to", start: 9}});
    // Nothing behind it yet is a question of its own: who is there?
    expect(filterDraft("an:")).toEqual({text: "", prefix: {kind: "person", mode: "to", start: 0}});
    // The end of another word is no prefix.
    expect(filterDraft("davon:anna")?.prefix).toBeNull();
});

test("a prefix can ask for a label", () => {
    expect(filterDraft("plan tag:uni")).toEqual({text: "uni", prefix: {kind: "label", start: 5}});
    expect(filterDraft("von:anna Label: uni kram")).toEqual({text: "uni kram", prefix: {kind: "label", start: 9}});
    // "Montag:" ends like one.
    expect(filterDraft("montag:uni")?.prefix).toBeNull();
});

test("without a prefix it takes two letters", () => {
    expect(filterDraft("plan an")).toEqual({text: "plan an", prefix: null});
    expect(filterDraft("plan a")).toBeNull();
    expect(filterDraft("  ")).toBeNull();
});

test("the last words are found by their number", () => {
    expect(startOfLastWords("plan  anna berg ", 2)).toBe(6);
    expect(startOfLastWords("anna", 1)).toBe(0);
    expect(startOfLastWords("anna", 0)).toBe(4);
});

test("the modes go around in both directions", () => {
    expect(nextMode("with", 1)).toBe("from");
    expect(nextMode("to", 1)).toBe("with");
    expect(nextMode("with", -1)).toBe("to");
});
