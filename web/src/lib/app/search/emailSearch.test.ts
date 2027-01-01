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

    expect(asked).toBe("/api/emails/search?query=a%26b+c");
    expect(email).toMatchObject({id: "1", avatarUrl: "/a", avatarPadding: 0.1, missing: ["x"]});
});

test("filters are asked for by what they are to the mail", async () => {
    let asked = "";
    globalThis.fetch = (async (url: string) => {
        asked = url;
        return Response.json({emails: []});
    }) as unknown as typeof fetch;
    const person = (id: string) => ({id, name: null, address: `${id}@x`, avatarUrl: null, avatarPadding: null});

    await findEmails("", [
        {kind: "person", person: person("1"), mode: "from"},
        {kind: "person", person: person("2"), mode: "with"},
        {kind: "person", person: person("3"), mode: "from"},
        {kind: "label", label: {id: "4", name: "Uni", color: "#112233"}},
    ]);

    expect(Object.fromEntries(new URL(asked, "http://x").searchParams)).toEqual({query: "", from: "1,3", with: "2", labels: "4"});
});

test("a server that does not answer is an error, not an empty result", () => {
    globalThis.fetch = (async () => new Response(null, {status: 500})) as unknown as typeof fetch;
    expect(findEmails("x")).rejects.toThrow();
});
