import {afterEach, expect, test} from "bun:test";
import {findEmails, matchParts} from "./emailSearch";

const realFetch = globalThis.fetch;
afterEach(() => void (globalThis.fetch = realFetch));

test("a text is split along its matches", () => {
    expect(matchParts({text: "Stromrechnung", matches: [{start: 5, end: 13}]})).toEqual([
        {text: "Strom", matched: false},
        {text: "rechnung", matched: true},
    ]);
    expect(matchParts({text: "ab", matches: [{start: 0, end: 1}, {start: 1, end: 2}]})).toEqual([
        {text: "a", matched: true},
        {text: "b", matched: true},
    ]);
    expect(matchParts({text: "", matches: []})).toEqual([]);
});

test("the query is encoded, and the answer read", async () => {
    let asked = "";
    globalThis.fetch = (async (url: string) => {
        asked = url;
        return Response.json({emails: [{id: "1", avatar_url: "/a", avatar_padding: 0.1, missing: ["x"]}]});
    }) as unknown as typeof fetch;

    const [email] = await findEmails("a&b c");

    expect(asked).toBe("/api/emails/search?query=a%26b%20c");
    expect(email).toMatchObject({id: "1", avatarUrl: "/a", avatarPadding: 0.1, missing: ["x"]});
});

test("a server that does not answer is an error, not an empty result", () => {
    globalThis.fetch = (async () => new Response(null, {status: 500})) as unknown as typeof fetch;
    expect(findEmails("x")).rejects.toThrow();
});
