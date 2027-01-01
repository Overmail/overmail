import {expect, test} from "bun:test";
import {nextMode, personDraft, startOfLastWords} from "./peopleSearch";

test("a prefix says what the person is, and the last one counts", () => {
    expect(personDraft("von:anna")).toEqual({text: "anna", prefix: {mode: "from", start: 0}});
    expect(personDraft("plan To: ben a")).toEqual({text: "ben a", prefix: {mode: "to", start: 5}});
    expect(personDraft("von:anna an:b")).toEqual({text: "b", prefix: {mode: "to", start: 9}});
    // Nothing behind it yet is a question of its own: who is there?
    expect(personDraft("an:")).toEqual({text: "", prefix: {mode: "to", start: 0}});
    // The end of another word is no prefix.
    expect(personDraft("davon:anna")?.prefix).toBeNull();
});

test("without a prefix it takes two letters", () => {
    expect(personDraft("plan an")).toEqual({text: "plan an", prefix: null});
    expect(personDraft("plan a")).toBeNull();
    expect(personDraft("  ")).toBeNull();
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
