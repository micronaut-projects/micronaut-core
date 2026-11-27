import { afterAll, beforeAll, describe, expect, it, vi } from "vitest";
import { inject } from "micronaut/test";
import { LoggingSystem, LogLevel } from "java:io.micronaut.logging";
import { LoggedLines } from "java:io.micronaut.docs.logging";
import { Logger } from "micronaut";
import { SoldOut, Stockroom, Till } from "./logging";

beforeAll(() => {
    LoggedLines.listen();
});

afterAll(() => {
    LoggedLines.stop();
    inject(LoggingSystem).setLogLevel("docs.logging", LogLevel.NOT_SPECIFIED);
});

describe("the console of a module", () => {
    it("logs with a logger named after the module, at the level set for it", () => {
        const stockroom = inject(Stockroom);
        const levels = inject(LoggingSystem);

        levels.setLogLevel("docs.logging", LogLevel.DEBUG);
        expect(stockroom.take("salt", 1)).toBe(2);
        expect([...LoggedLines.taken("docs.logging")]).toEqual(["docs.logging DEBUG taking 1 of salt"]);

        // the level of a part of an application, as the configuration sets it with logger.levels.docs
        levels.setLogLevel("docs", LogLevel.WARN);
        levels.setLogLevel("docs.logging", LogLevel.NOT_SPECIFIED);
        expect(() => stockroom.take("salt", 9)).toThrow(SoldOut);
        expect([...LoggedLines.taken("docs.logging")]).toEqual(["docs.logging WARN salt is sold out"]);
        levels.setLogLevel("docs", LogLevel.NOT_SPECIFIED);
    });

    // tag::spy[]
    it("calls what a test puts in the place of a method of the console", () => {
        const warned = vi.spyOn(console, "warn").mockImplementation(() => undefined);
        try {
            expect(() => inject(Stockroom).take("salt", 9)).toThrow(SoldOut);
            expect(warned).toHaveBeenCalledWith("%s is sold out", "salt");
        } finally {
            warned.mockRestore();
        }
    });
    // end::spy[]
});

describe("a logger", () => {
    it("logs lines with fields, with an error, and with the fields it was given", () => {
        const till = inject(Till);
        inject(LoggingSystem).setLogLevel("docs.logging", LogLevel.DEBUG);
        LoggedLines.taken("docs.logging");

        expect(till.sell("ada", "salt", 1)).toBe(true);
        expect(till.sell("bob", "salt", 9)).toBe(false);

        expect([...LoggedLines.taken("docs.logging")]).toEqual([
            "docs.logging DEBUG taking 1 of salt",
            "docs.logging.audit INFO Sold {tenant=ada, sku=salt, quantity=1, left=1}",
            "docs.logging.audit DEBUG asked for 1 of salt {tenant=ada}",
            "docs.logging DEBUG taking 9 of salt",
            "docs.logging WARN salt is sold out",
            "docs.logging.audit ERROR Not sold {tenant=bob, sku=salt, quantity=9} (salt)",
            "docs.logging.audit DEBUG asked for 9 of salt {tenant=bob}",
        ]);
    });

    it("writes nothing, and calls no function, for a level that is off", () => {
        inject(LoggingSystem).setLogLevel("docs.logging", LogLevel.INFO);
        const log = new Logger("docs.logging.audit");
        let called = 0;

        log.debug(() => {
            called++;
            return "not written";
        });

        expect(called).toBe(0);
        expect(log.isEnabled("debug")).toBe(false);
        expect(log.isEnabled("info")).toBe(true);
        expect([...LoggedLines.taken("docs.logging")]).toEqual([]);
    });
});
