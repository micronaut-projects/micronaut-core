import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { afterEach, aroundEach, describe, expect, it } from "vitest";

@MicronautTest
@Property({ name: "example.transactions", value: "true" })
class FailingTransactions {
}

let failing = false;

afterEach(() => {
    if (failing) {
        failing = false;
        throw new Error("thrown after the test");
    }
});

it("passes", () => {
    expect(1).toBe(1);
});

it("fails in its transaction", () => {
    expect(1).toBe(2);
});

it("fails as it is cleaned up", () => {
    failing = true;
});

it("cannot begin", () => {
    expect(1).toBe(1);
});

describe("a hook around", () => {
    aroundEach(async (runTest) => {
        await runTest();
        throw new Error("thrown around the test");
    });

    it("fails as its hook ends", () => {
        expect(1).toBe(1);
    });
});

it.fails("passes, and was to fail", () => {
    expect(1).toBe(1);
});

it("skips itself", ({ skip }) => {
    skip();
});

it("passes after them", () => {
    expect(1).toBe(1);
});
