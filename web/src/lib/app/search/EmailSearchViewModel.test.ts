import {afterEach, beforeEach, expect, test} from "bun:test";
import {EmailSearchViewModel} from "./EmailSearchViewModel.svelte";
import {subjectKey} from "./searchFilters";

const ANNA = {id: "anna", name: "Anna Berg", address: "anna@x", avatar_url: null, avatar_padding: null};
const BEN = {id: "ben", name: "Ben", address: "ben@x", avatar_url: null, avatar_padding: null};

const UNI = {id: "uni", name: "Uni Kram", color: "#112233"};

const realFetch = globalThis.fetch;
/** What the server says; the mails asked for are kept in [asked]. */
let people: {words: number; matches: unknown[]};
let labels: {words: number; matches: unknown[]};
let emails: {id: string}[];
let asked: URLSearchParams[];

beforeEach(() => {
    people = {words: 0, matches: []};
    labels = {words: 0, matches: []};
    emails = [{id: "m1"}, {id: "m2"}];
    asked = [];
    globalThis.fetch = (async (url: string) => {
        const {pathname, searchParams} = new URL(url, "http://x");
        if (pathname.endsWith("/suggestions")) return Response.json({people, labels});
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
    people = {words: 1, matches: [ANNA, BEN]};
    const search = await typed("plan an");

    expect(search.options.map((o) => o.key)).toEqual(["person-anna", "person-ben", "email-m1", "email-m2", "assistant"]);
    expect(option(search)).toBe("email-m1");
    expect(press(search, "Enter")).toBe(false);

    press(search, "ArrowUp");
    expect(option(search)).toBe("person-ben");
});

test("Tab walks the modes of a highlighted person, and Enter takes them in", async () => {
    people = {words: 2, matches: [ANNA]};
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
    expect(search.filters.length).toBe(1);
    expect(search.filters[0]).toMatchObject({person: {id: "anna"}, mode: "to"});
    // The name is the filter now, the rest is still searched for.
    expect(search.query).toBe("plan ");
    await settled();
    expect(Object.fromEntries(asked.at(-1)!)).toEqual({query: "plan", to: "anna"});
    expect(search.mode).toBe("with");
});

test("a prefix highlights the person, sets the mode and goes along with the name", async () => {
    people = {words: 1, matches: [ANNA]};
    const search = await typed("plan von:an");

    expect(option(search)).toBe("person-anna");
    expect(search.mode).toBe("from");
    press(search, "Enter");
    expect(search.query).toBe("plan ");
    expect(search.filters[0]).toMatchObject({mode: "from"});
});

test("a word behind a name that is done does not belong to the prefix", async () => {
    people = {words: 1, matches: [BEN]};
    const search = await typed("von:anna plan ben");

    expect(search.mode).toBe("with");
    search.add(search.people[0]);
    expect(search.query).toBe("von:anna plan ");
});

test("text behind the caret stays when a person is taken in", async () => {
    people = {words: 1, matches: [ANNA]};
    const search = new EmailSearchViewModel();
    search.edit("anna plan", 4);
    await settled();

    search.add(search.people[0]);
    expect(search.query).toBe("plan");
});

test("what was found stays until the next answer, and only the first search is a loading state", async () => {
    people = {words: 1, matches: [ANNA]};
    const search = new EmailSearchViewModel();
    search.edit("an", 2);
    expect(search.isFirstSearch).toBe(true);
    await settled();

    const shown = search.options.map((o) => o.key);
    emails = [];
    people = {words: 0, matches: []};
    search.edit("anx", 3);
    expect(search.isSearching).toBe(true);
    expect(search.isFirstSearch).toBe(false);
    expect(search.options.map((o) => o.key)).toEqual(shown);

    await settled();
    expect(search.isSearching).toBe(false);
    expect(search.options.map((o) => o.key)).toEqual(["assistant"]);

    // Nothing found is an answer too, and stays one while the next is on its way.
    search.edit("anxy", 4);
    expect(search.isFirstSearch).toBe(false);
});

test("somebody offered for what was typed before is taken in place of their own words", async () => {
    people = {words: 1, matches: [ANNA]};

    const goneOn = await typed("plan an");
    goneOn.edit("plan ann", 8);
    goneOn.add(goneOn.people[0]);
    expect(goneOn.query).toBe("plan ");
    expect(goneOn.people).toEqual([]);

    const nextWord = await typed("plan an");
    nextWord.edit("plan anna ber", 13);
    nextWord.add(nextWord.people[0]);
    expect(nextWord.query).toBe("plan ber");

    const takenBack = await typed("plan von:ann");
    takenBack.edit("plan von:a", 10);
    takenBack.add(takenBack.people[0]);
    expect(takenBack.query).toBe("plan ");

    const another = await typed("plan an");
    another.edit("urlaub", 6);
    another.add(another.people[0]);
    expect(another.query).toBe("urlaub ");
});

test("a search that fails says so until the next answer", async () => {
    const working = globalThis.fetch;
    globalThis.fetch = (async () => new Response(null, {status: 500})) as unknown as typeof fetch;
    const search = await typed("plan");
    expect(search.failed).toBe(true);
    expect(search.isSearching).toBe(false);

    globalThis.fetch = working;
    search.edit("plans", 5);
    expect(search.failed).toBe(true);
    expect(search.isSearching).toBe(true);
    await settled();
    expect(search.failed).toBe(false);
    expect(search.results.length).toBe(2);
});

test("Backspace at the beginning takes the last filter out, and only there", async () => {
    const search = new EmailSearchViewModel();
    search.filters = [
        {kind: "person", person: {...ANNA, avatarUrl: null, avatarPadding: null}, mode: "from"},
        {kind: "person", person: {...BEN, avatarUrl: null, avatarPadding: null}, mode: "to"},
    ];

    expect(press(search, "Backspace")).toBe(false);
    expect(press(search, "Backspace", {atStart: true})).toBe(true);
    expect(search.filters.map(subjectKey)).toEqual(["person-anna"]);
    press(search, "Backspace", {atStart: true});
    expect(press(search, "Backspace", {atStart: true})).toBe(false);
    await settled();
    expect(search.isBlank).toBe(true);
    expect(search.results).toEqual([]);
});

test("the arrows walk the filters, where Tab and Delete change them", async () => {
    const search = new EmailSearchViewModel();
    search.filters = [
        {kind: "person", person: {...ANNA, avatarUrl: null, avatarPadding: null}, mode: "from"},
        {kind: "person", person: {...BEN, avatarUrl: null, avatarPadding: null}, mode: "to"},
    ];

    press(search, "ArrowLeft", {atStart: true});
    expect(search.selectedFilter).toBe(1);
    press(search, "ArrowLeft", {atStart: true});
    press(search, "ArrowLeft", {atStart: true});
    expect(search.selectedFilter).toBe(0);
    press(search, "Tab");
    expect(search.filters[0]).toMatchObject({mode: "to"});
    press(search, "Delete");
    expect(search.filters.map(subjectKey)).toEqual(["person-ben"]);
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

test("labels stand between the people and the mails, and are taken in by their own words", async () => {
    people = {words: 1, matches: [ANNA]};
    labels = {words: 2, matches: [UNI]};
    const search = await typed("plan uni kram");
    expect(search.options.map((o) => o.key)).toEqual(["person-anna", "label-uni", "email-m1", "email-m2", "assistant"]);

    press(search, "ArrowUp");
    expect(option(search)).toBe("label-uni");
    // There is no mode to go to, and nowhere else either.
    expect(press(search, "Tab")).toBe(true);
    press(search, "Enter");

    expect(search.filters).toEqual([{kind: "label", label: UNI}]);
    expect(search.query).toBe("plan ");
    await settled();
    expect(Object.fromEntries(asked.at(-1)!)).toEqual({query: "plan", labels: "uni"});

    press(search, "ArrowLeft", {atStart: true});
    expect(press(search, "Tab")).toBe(true);
    press(search, "Backspace");
    expect(search.filters).toEqual([]);
});

test("behind a prefix only what it asks for is offered", async () => {
    people = {words: 1, matches: [ANNA]};
    labels = {words: 1, matches: [UNI]};

    const byLabel = await typed("plan tag:un");
    expect(byLabel.options.map((o) => o.key)).toEqual(["label-uni", "email-m1", "email-m2", "assistant"]);
    expect(option(byLabel)).toBe("label-uni");
    press(byLabel, "Enter");
    expect(byLabel.query).toBe("plan ");

    const byPerson = await typed("von:an");
    expect(byPerson.labels).toEqual([]);
    expect(option(byPerson)).toBe("person-anna");

    // Once the label is done, a name behind it is a name again.
    const behind = await typed("tag:uni plan an");
    expect(behind.people.length).toBe(1);
    expect(behind.mode).toBe("with");
});

test("the assistant is the last option, and the one left when nothing is found", async () => {
    const search = await typed("plan");
    expect(option(search)).toBe("email-m1");
    press(search, "ArrowUp");
    expect(option(search)).toBe("assistant");
    // Opening it is the component's business, like a mail.
    expect(press(search, "Enter")).toBe(false);

    emails = [];
    search.edit("xylophon", 8);
    await settled();
    expect(option(search)).toBe("assistant");

    search.clear();
    expect(search.options).toEqual([]);
});

test("the assistant is not what Enter takes while the search is still on", async () => {
    emails = [];
    const search = await typed("xylophon");
    search.edit("xylophone", 9);
    expect(search.highlighted).toBe(-1);
});

test("the preview is the highlighted mail, and stays when the highlight leaves the mails", async () => {
    people = {words: 1, matches: [ANNA]};
    const search = await typed("plan an");
    expect(search.previewed?.id).toBe("m1");

    press(search, "ArrowDown");
    expect(search.previewed?.id).toBe("m2");
    press(search, "ArrowDown");
    expect(option(search)).toBe("assistant");
    expect(search.previewed?.id).toBe("m2");
    press(search, "ArrowDown");
    expect(option(search)).toBe("person-anna");
    expect(search.previewed?.id).toBe("m2");

    // Gone from the results, it is gone from the preview.
    emails = [{id: "m3"}];
    search.edit("plan ann", 8);
    await settled();
    expect(search.previewed?.id).toBe("m3");

    emails = [];
    search.edit("plan anna", 9);
    await settled();
    expect(search.previewed).toBeNull();
});
