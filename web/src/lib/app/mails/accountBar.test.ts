import {expect, test} from "bun:test";
import {accountBar} from "./accountBar";

const work = {id: "work", color: "#3b82f6"};

test("a mailbox without a colour draws no bar", () => {
    expect(accountBar({id: "home", color: null}, "home", "home")).toBeNull();
});

test("a row on its own is rounded at both ends", () => {
    expect(accountBar(work, undefined, "home")).toEqual({color: "#3b82f6", joinsAbove: false, joinsBelow: false});
});

test("a run is rounded only where it starts and where it ends", () => {
    expect(accountBar(work, "home", "work")).toMatchObject({joinsAbove: false, joinsBelow: true});
    expect(accountBar(work, "work", "work")).toMatchObject({joinsAbove: true, joinsBelow: true});
    expect(accountBar(work, "work", undefined)).toMatchObject({joinsAbove: true, joinsBelow: false});
});
