import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { TestTransactions } from "java:example.transactions";
import { inject } from "micronaut/test";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";

@MicronautTest
@Property({ name: "example.transactions", value: "true" })
class TransactionalTests {
}

const later = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));
const current = () => inject(TestTransactions).current();
const collected = current();
const seen = new Set<number>();

describe("each test", () => {
    let before = 0;

    beforeAll(async () => {
        expect(current()).toBe(0);
        await later(1);
        expect(current()).toBe(0);
    });

    beforeEach(async () => {
        before = current();
        expect(before).toBeGreaterThan(0);
        await later(1);
        expect(current()).toBe(before);
    });

    afterEach(async () => {
        await later(1);
        expect(current()).toBe(before);
    });

    afterAll(async () => {
        expect(current()).toBe(0);
        await later(1);
        expect(current()).toBe(0);
    });

    it("runs in the transaction of its hooks", async () => {
        expect(current()).toBe(before);
        await later(5);
        expect(current()).toBe(before);
        seen.add(current());
    });

    it("has a transaction of its own", () => {
        expect(current()).toBe(before);
        expect(seen.has(current())).toBe(false);
        seen.add(current());
    });

    let attempts = 0;
    it("begins another when it is tried again", { retry: 1 }, () => {
        expect(seen.has(current())).toBe(false);
        seen.add(current());
        attempts++;
        expect(attempts).toBe(2);
    });
});

describe("tests that run at once", () => {
    const numbers = new Set<number>();
    let open: () => void = () => undefined;
    const opened = new Promise<void>((resolve) => {
        open = resolve;
    });

    it.concurrent.each([1, 2, 3, 4, 5, 6, 7])("keep their transactions apart, number %i", async (index) => {
        const mine = current();
        expect(numbers.has(mine)).toBe(false);
        numbers.add(mine);
        await later(index * 3);
        expect(current()).toBe(mine);
        // settled by the first of them, for all that wait
        if (numbers.values().next().value === mine) {
            open();
        }
        await opened;
        expect(current()).toBe(mine);
    });
});

it("is collected outside a transaction", () => {
    expect(collected).toBe(0);
});
