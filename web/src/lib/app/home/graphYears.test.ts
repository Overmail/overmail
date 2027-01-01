import {expect, test} from "bun:test";
import {graphYears} from "./graphYears";

test("the current year stays when another one is selected, with or without mail in it", () => {
    expect(graphYears([2025, 2026], 2027, 2026)).toEqual([2027, 2026, 2025]);
    expect(graphYears([2025, 2026, 2027], 2027, 2026)).toEqual([2027, 2026, 2025]);
});

test("the selected year is listed even if the mailbox has no mail in it", () => {
    expect(graphYears([2026], 2026, 2024)).toEqual([2026, 2024]);
});

test("before the server has answered there is only the current year", () => {
    expect(graphYears([], 2027, 2027)).toEqual([2027]);
});
