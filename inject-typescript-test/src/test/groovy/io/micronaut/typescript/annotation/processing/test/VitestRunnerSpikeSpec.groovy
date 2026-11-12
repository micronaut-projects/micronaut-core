/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import io.micronaut.context.polyglot.PolyglotValueConverter
import io.micronaut.context.typescript.JsBeanHolder
import io.micronaut.context.typescript.JsEventLoop
import io.micronaut.context.typescript.JsRuntime
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.proxy.ProxyExecutable
import spock.lang.Requires

import java.util.concurrent.TimeUnit
import java.util.function.Function
import java.util.function.Supplier

/**
 * Spike S7: tests written against Vitest's API run in the JVM, on Vitest's own runner and assertions, loaded by the
 * module loader of the run time with no Node, and a test is given beans of the application it runs in.
 *
 * <p>It runs where {@code -Pmicronaut.typescript.node-modules} names a {@code node_modules} directory with Vitest's
 * packages, which the build then writes to the class path of the tests. For version 4 those are
 * {@code @vitest/runner} and {@code @vitest/expect}, and a few lines stand in for the {@code vitest} module. With
 * {@code -Pmicronaut.typescript.vitest-version=5} it is the {@code vitest} package itself: the test files import
 * the real module, and the run is driven by its own {@code TestRunner}.</p>
 */
@Requires({ System.getProperty("micronaut.typescript.vitest") })
class VitestRunnerSpikeSpec extends AbstractTypeScriptTypeElementSpec {

    // What the compiler is told about the two modules a test imports. Vitest's own declarations are not used here.
    private static final String DECLARATIONS = '''\
declare module "vitest" {
    type Body = () => void | Promise<void>;
    interface TestApi {
        (name: string, body: Body): void;
        skip(name: string, body?: Body): void;
        (name: string, body: Body, timeout: number): void;
        each<T extends unknown[]>(cases: T[]): (name: string, body: (...values: T) => void | Promise<void>) => void;
    }
    export const it: TestApi;
    export const test: TestApi;
    export function describe(name: string, body: () => void): void;
    export function beforeAll(body: Body): void;
    export function beforeEach(body: Body): void;
    export function afterEach(body: Body): void;
    export function afterAll(body: Body): void;
    export function expect(value: unknown): any;
    export const vi: {
        fn<T extends (...values: any[]) => unknown>(implementation?: T): T & { mock: { calls: unknown[][] } };
        spyOn<T extends object>(target: T, method: keyof T): unknown;
        // what only the vitest module itself has
        useFakeTimers(): void;
        useRealTimers(): void;
        advanceTimersByTime(milliseconds: number): void;
        mock(path: string): void;
    };
    export namespace expect {
        function objectContaining(value: object): unknown;
        function any(type: unknown): unknown;
        function soft(value: unknown): any;
        function poll(read: () => unknown, options?: { interval?: number; timeout?: number }): any;
        function assertions(count: number): void;
    }
}

declare module "micronaut/test" {
    export function inject<T>(type: abstract new (...args: any[]) => T): T;
    // a Java interface is declared as a value that constructs nothing, so its type is named
    export function inject<T>(type: object): T;
    export function test(name: string, body: (fixtures: { inject: typeof inject }) => void | Promise<void>): void;
}
'''

    private static final String GREETER = '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    greet(name: string): string {
        return `Hello ${name}`;
    }

    async greetLater(name: string): Promise<string> {
        await Promise.resolve();
        return this.greet(name);
    }
}
'''

    private static final String TESTS = '''\
import { afterAll, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { inject, test } from "micronaut/test";
import { ApplicationContext } from "java:io.micronaut.context";
import { Greeter } from "./greeter";

describe("greeter", () => {
    const calls: string[] = [];

    beforeAll(() => {
        calls.push("beforeAll");
    });

    beforeEach(async () => {
        await Promise.resolve();
        calls.push("beforeEach");
    });

    afterAll(() => {
        calls.length = 0;
    });

    it("greets", () => {
        const greeter = inject(Greeter);
        expect(greeter).toBeInstanceOf(Greeter);
        expect(greeter.greet("Sam")).toBe("Hello Sam");
        expect(calls).toEqual(["beforeAll", "beforeEach"]);
    });

    it("greets later", async () => {
        await expect(inject(Greeter).greetLater("Sam")).resolves.toBe("Hello Sam");
        expect(calls).toHaveLength(3);
    });

    test("is given what it asks for by name", ({ inject }) => {
        expect(inject(Greeter).greet("Ada")).toMatch(/^Hello/);
    });

    it("is given a Java bean by its type", () => {
        expect(inject<ApplicationContext>(ApplicationContext).isRunning()).toBe(true);
    });

    it.each([[1, 1, 2], [2, 3, 5]])("adds %i and %i", (a, b, sum) => {
        expect(a + b).toBe(sum);
    });

    it.skip("is left out", () => {
        throw new Error("never runs");
    });

    it("spies on a method of a bean", () => {
        const greeter = inject(Greeter);
        const greet = vi.spyOn(greeter, "greet");
        const callback = vi.fn((name: string) => greeter.greet(name));
        expect(callback("Sam")).toBe("Hello Sam");
        expect(callback).toHaveBeenCalledWith("Sam");
        expect(greet).toHaveBeenCalledTimes(1);
    });

    it("expects errors", async () => {
        expect(() => { throw new TypeError("not a name"); }).toThrow(TypeError);
        await expect(Promise.reject(new Error("refused"))).rejects.toThrow("refused");
        expect({ title: "Dune", pages: 412 }).toMatchObject({ title: "Dune" });
    });

    describe("failures", () => {
        it("compares objects", () => {
            expect({ title: "Dune", pages: [1, 2] }).toEqual({ title: "Dune", pages: [1, 3] });
        });

        it("throws after an await", async () => {
            await Promise.resolve();
            throw new Error("thrown by the test");
        });

        it("matches part of an object", () => {
            expect({ title: "Dune", pages: 412 }).toEqual(expect.objectContaining({ title: "Emma" }));
        });

        it("never ends", () => new Promise<void>(() => {}), 50);

        it("is thrown a Java exception", () => {
            class Unknown {
            }
            inject(Unknown);
        });
    });
});
'''

    // What the vitest module of version 5 has that the two packages of version 4 do not
    private static final String WHOLE_MODULE_TESTS = '''\
import { describe, expect, it, vi } from "vitest";

describe("the vitest module", () => {
    it("has fake timers", () => {
        vi.useFakeTimers();
        let fired = false;
        setTimeout(() => {
            fired = true;
        }, 1000);
        vi.advanceTimersByTime(1000);
        vi.useRealTimers();
        expect(fired).toBe(true);
    });

    it("polls", async () => {
        let reads = 0;
        await expect.poll(() => ++reads, { interval: 5 }).toBeGreaterThan(2);
    });

    it("collects soft failures", () => {
        expect.soft(1).toBe(2);
        expect.soft(2).toBe(3);
    });

    it("counts assertions", () => {
        expect.assertions(2);
        expect(1).toBe(1);
    });

    it("matches a snapshot", () => {
        expect({ title: "Dune" }).toMatchSnapshot();
    });


    it("mocks a module", () => {
        vi.mock("./greeter");
    });
});
'''

    @Requires({ System.getProperty("micronaut.typescript.vitest") == "5" })
    void "the vitest module of version 5 runs on its own TestRunner, with what the two packages of version 4 lack"() {
        given:
        ApplicationContext context = buildContext(
            ["app/greeter.ts": GREETER, "app/whole.test.ts": WHOLE_MODULE_TESTS],
            ["types/modules.d.ts": DECLARATIONS],
            [:])
        JsRuntime runtime = context.getBean(JsRuntime)
        JsEventLoop loop = runtime.group().loops().get(0)

        when:
        ProxyExecutable beans = { Value[] arguments -> null } as ProxyExecutable
        String report = loop.submit({
            Value driver = loop.exported("/micronaut-vitest/driver.js", "Driver")
            return loop.toCompletableFuture(driver.invokeMember("run", '["/app/whole.test.js"]', beans), { Value value -> value.asString() } as PolyglotValueConverter<String>)
        } as Supplier).thenCompose(Function.identity()).get(60, TimeUnit.SECONDS)
        List<Map> tests = JsonMapper.createDefault().readValue(report, Argument.listOf(Argument.mapOf(String, Object)))
        println tests.collect { "${it.name}: ${it.state} ${it.errors.collect { e -> e.message }}" }.join("\n")

        String snapshots = loop.submit({ loop.exported("/micronaut-vitest/driver.js", "Driver").invokeMember("snapshots").asString() } as Supplier).get(10, TimeUnit.SECONDS)
        Map<String, String> written = JsonMapper.createDefault().readValue(snapshots, Argument.mapOf(String, String))
        Map<String, Map> byName = tests.collectEntries { [(it.name): it] }

        then: "timers the test moves, and an assertion that is tried again until it holds"
        byName["has fake timers"].state == "pass"
        byName["polls"].state == "pass"

        and: "every soft assertion that failed is reported, not only the first"
        byName["collects soft failures"].state == "fail"
        byName["collects soft failures"].errors*.message == ["expected 1 to be 2 // Object.is equality", "expected 2 to be 3 // Object.is equality"]

        and: "the number of assertions a test announced is checked when it ends, which Vitest's TestRunner does"
        byName["counts assertions"].state == "fail"
        byName["counts assertions"].errors[0].message == "expected number of assertions to be 2, but got 1"

        and: "a snapshot is written through the environment the run supplies, where Java can keep it as a file"
        byName["matches a snapshot"].state == "pass"
        written.keySet() == ["/app/__snapshots__/whole.test.js.snap"] as Set
        written.values().first().contains('exports[`the vitest module > matches a snapshot 1`]')
        written.values().first().contains('"title": "Dune"')

        and: "a module cannot be mocked: that is done by a transform of Vite"
        byName["mocks a module"].state == "fail"
        byName["mocks a module"].errors[0].message.contains("Vitest mocker was not initialized")

        cleanup:
        context?.close()
    }

    void "a test file written against Vitest runs on Vitest's runner, with beans of the application"() {
        given:
        ApplicationContext context = buildContext(
            ["app/greeter.ts": GREETER, "app/greeter.test.ts": TESTS],
            ["types/modules.d.ts": DECLARATIONS],
            [:])
        JsRuntime runtime = context.getBean(JsRuntime)
        JsEventLoop loop = runtime.group().loops().get(0)

        when: "the driver is started on a loop, with what gives a test the bean of a class"
        ProxyExecutable beans = { Value[] arguments ->
            Value type = arguments[0]
            if (type.isHostObject() && type.asHostObject() instanceof Class) {
                return context.getBean((Class) type.asHostObject())
            }
            Collection<JsBeanHolder> holders = context.getBeansOfType(JsBeanHolder)
            JsBeanHolder holder = holders.find { it.micronautJsBean().type(loop).equals(type) }
            if (holder == null) {
                throw new IllegalArgumentException("No bean of the class among " + holders*.getClass()*.name)
            }
            return holder.micronautJsBean().instance(loop)
        } as ProxyExecutable
        String report = loop.submit({
            Value driver = loop.exported("/micronaut-vitest/driver.js", "Driver")
            return loop.toCompletableFuture(driver.invokeMember("run", '["/app/greeter.test.js"]', beans), { Value value -> value.asString() } as PolyglotValueConverter<String>)
        } as Supplier).thenCompose(Function.identity()).get(60, TimeUnit.SECONDS)
        List<Map> tests = JsonMapper.createDefault().readValue(report, Argument.listOf(Argument.mapOf(String, Object)))
        Map<String, Map> byName = tests.collectEntries { [(it.name): it] }
        println tests.collect { "${it.suites.join(' > ')} > ${it.name}: ${it.state}" }.join("\n")

        then: "Java is told of every test, by its name and the suites it is in"
        tests*.name == ["greets", "greets later", "is given what it asks for by name", "is given a Java bean by its type",
                        "adds 1 and 1", "adds 2 and 3", "is left out", "spies on a method of a bean", "expects errors",
                        "compares objects", "throws after an await", "matches part of an object", "never ends", "is thrown a Java exception"]
        byName["greets"].suites == ["greeter"]
        byName["compares objects"].suites == ["greeter", "failures"]

        and: "and of its outcome"
        tests.findAll { it.state == "pass" }*.name == ["greets", "greets later", "is given what it asks for by name",
                                                        "is given a Java bean by its type", "adds 1 and 1", "adds 2 and 3",
                                                        "spies on a method of a bean", "expects errors"]
        byName["is left out"].state == "skip"
        tests.findAll { it.state == "fail" }*.name == ["compares objects", "throws after an await", "matches part of an object",
                                                        "never ends", "is thrown a Java exception"]

        and: "a test that does not end is stopped by Vitest's timeout, on the timers of the event loop"
        byName["never ends"].errors[0].message.contains("timed out in 50ms")

        and: "a Java exception fails the test, though Vitest cannot read it as it reads an error of JavaScript"
        byName["is thrown a Java exception"].errors[0].message.contains("No bean of the class")
        byName["is thrown a Java exception"].errors[0].message.contains("Failed to fully serialize error")

        and: "a failed assertion comes with the difference Vitest prints"
        Map compared = byName["compares objects"].errors[0]
        compared.name == "AssertionError"
        compared.diff.contains("-     3,")
        compared.diff.contains("+     2,")

        and: "a failure names the line of the TypeScript source"
        StackTraceElement[] frames = runtime.stackTrace((String) compared.stack)
        frames.find { it.fileName == "app/greeter.test.ts" }?.lineNumber == TESTS.readLines().findIndexOf { it.contains("pages: [1, 3]") } + 1
        Map thrown = byName["throws after an await"].errors[0]
        thrown.message == "thrown by the test"
        runtime.stackTrace((String) thrown.stack).find { it.fileName == "app/greeter.test.ts" }?.lineNumber == TESTS.readLines().findIndexOf { it.contains('new Error("thrown by the test")') } + 1

        cleanup:
        context?.close()
    }
}
