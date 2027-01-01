import {afterEach, beforeEach, expect, test} from "bun:test";
import {EmailSearchViewModel} from "./EmailSearchViewModel.svelte";

const ANNA = {id: "anna", name: "Anna Berg", address: "anna@x", avatar_url: null, avatar_padding: null};
const BEN = {id: "ben", name: "Ben", address: "ben@x", avatar_url: null, avatar_padding: null};

const realFetch = globalThis.fetch;
/** What the server says; the mails asked for are kept in [asked]. */
let people: {words: number; people: unknown[]};
let emails: {id: string}[];
let asked: URLSearchParams[];

beforeEach(() => {
    people = {words: 0, people: []};
    emails = [{id: "m1"}, {id: "m2"}];
    asked = [];
    globalThis.fetch = (async (url: string) => {
        const {pathname, searchParams} = new URL(url, "http://x");
        if (pathname.endsWith("/people")) return Response.json(people);
        asked.push(searchParams);
        return Response.json({emails});
    }) as unknown as typeof fetch;
});
afterEach(() => void (globalThis.fetch = realFetch));

/** Past the debounce and the answers. */
const settled = () => Bun.sleep(180);

async function typed(text: string, search = new EmailSearchViewModel()) {
    search.edit(text, text.length);
    await settled();
    return search;
}

const press = (search: EmailSearchViewModel, key: string, {shiftKey = false, atStart = false} = {}) =>
    search.press({key, shiftKey, atStart});

const option = (search: EmailSearchViewModel) => search.options[search.highlighted]?.key;

test("people stand above the mails, and the best mail is what Enter opens", async () => {
    people = {words: 1, people: [ANNA, BEN]};
    const search = await typed("plan an");

    expect(search.options.map((o) => o.key)).toEqual(["person-anna", "person-ben", "email-m1", "email-m2"]);
    expect(option(search)).toBe("email-m1");
    expect(press(search, "Enter")).toBe(false);

    press(search, "ArrowUp");
    expect(option(search)).toBe("person-ben");
});

test("Tab walks the modes of a highlighted person, and Enter takes them in", async () => {
    people = {words: 2, people: [ANNA]};
    const search = await typed("plan anna berg");
    // On a mail Tab is the browser's.
    expect(press(search, "Tab")).toBe(false);

    press(search, "ArrowUp");
    expect(search.mode).toBe("with");
    press(search, "Tab");
    expect(search.mode).toBe("from");
    press(search, "Tab", {shiftKey: true});
    press(search, "Tab", {shiftKey: true});
    expect(search.mode).toBe("to");

    expect(press(search, "Enter")).toBe(true);
    expect(search.filters.map(({person, mode}) => [person.id, mode])).toEqual([["anna", "to"]]);
    // The name is the filter now, the rest is still searched for.
    expect(search.query).toBe("plan ");
    await settled();
    expect(Object.fromEntries(asked.at(-1)!)).toEqual({query: "plan", to: "anna"});
    expect(search.mode).toBe("with");
});

test("a prefix highlights the person, sets the mode and goes along with the name", async () => {
    people = {words: 1, people: [ANNA]};
    const search = await typed("plan von:an");

    expect(option(search)).toBe("person-anna");
    expect(search.mode).toBe("from");
    press(search, "Enter");
    expect(search.query).toBe("plan ");
    expect(search.filters[0].mode).toBe("from");
});

test("a word behind a name that is done does not belong to the prefix", async () => {
    people = {words: 1, people: [BEN]};
    const search = await typed("von:anna plan ben");

    expect(search.mode).toBe("with");
    search.add(search.people[0]);
    expect(search.query).toBe("von:anna plan ");
});

test("text behind the caret stays when a person is taken in", async () => {
    people = {words: 1, people: [ANNA]};
    const search = new EmailSearchViewModel();
    search.edit("anna plan", 4);
    await settled();

    search.add(search.people[0]);
    expect(search.query).toBe("plan");
});

test("people found for a text that is gone are not offered", async () => {
    people = {words: 1, people: [ANNA]};
    const search = await typed("anna");
    expect(search.people.length).toBe(1);

    search.edit("anna plan", 9);
    expect(search.people).toEqual([]);
});

test("Backspace at the beginning takes the last filter out, and only there", async () => {
    const search = new EmailSearchViewModel();
    search.filters = [
        {person: {...ANNA, avatarUrl: null, avatarPadding: null}, mode: "from"},
        {person: {...BEN, avatarUrl: null, avatarPadding: null}, mode: "to"},
    ];

    expect(press(search, "Backspace")).toBe(false);
    expect(press(search, "Backspace", {atStart: true})).toBe(true);
    expect(search.filters.map(({person}) => person.id)).toEqual(["anna"]);
    press(search, "Backspace", {atStart: true});
    expect(press(search, "Backspace", {atStart: true})).toBe(false);
    await settled();
    expect(search.isBlank).toBe(true);
    expect(search.results).toEqual([]);
});

test("the arrows walk the filters, where Tab and Delete change them", async () => {
    const search = new EmailSearchViewModel();
    search.filters = [
        {person: {...ANNA, avatarUrl: null, avatarPadding: null}, mode: "from"},
        {person: {...BEN, avatarUrl: null, avatarPadding: null}, mode: "to"},
    ];

    press(search, "ArrowLeft", {atStart: true});
    expect(search.selectedFilter).toBe(1);
    press(search, "ArrowLeft", {atStart: true});
    press(search, "ArrowLeft", {atStart: true});
    expect(search.selectedFilter).toBe(0);
    press(search, "Tab");
    expect(search.filters[0].mode).toBe("to");
    press(search, "Delete");
    expect(search.filters.map(({person}) => person.id)).toEqual(["ben"]);
    expect(search.selectedFilter).toBe(0);
    press(search, "ArrowRight");
    expect(search.selectedFilter).toBeNull();

    // Escape leaves the filter first, and the search only then.
    press(search, "ArrowLeft", {atStart: true});
    expect(press(search, "Escape")).toBe(true);
    expect(press(search, "Escape")).toBe(false);
    await settled();
    expect(Object.fromEntries(asked.at(-1)!)).toEqual({query: "", to: "ben"});
});
