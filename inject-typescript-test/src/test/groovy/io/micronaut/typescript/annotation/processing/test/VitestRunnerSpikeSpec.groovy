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
import io.micronaut.typescript.compiler.TypeScriptCompilationException
import io.micronaut.context.typescript.JsRuntime
import io.micronaut.context.typescript.vitest.VitestReport
import io.micronaut.context.typescript.vitest.VitestRun
import spock.lang.Requires

import java.nio.file.Files
import java.nio.file.Path

/**
 * Spike S7: tests written against Vitest's API run in the JVM on the vitest package itself, loaded by the module
 * loader of the run time with no Node, and a test is given beans of the application it runs in. The test files
 * import the real {@code vitest} module and are checked against its own declarations; the run is driven by its
 * {@code TestRunner}, with the runner Vitest's browser mode uses.
 *
 * <p>It runs where {@code -Pmicronaut.typescript.node-modules} names a {@code node_modules} directory with the
 * {@code vitest} package, which the build then writes to the class path of the tests.</p>
 */
@Requires({ System.getProperty("micronaut.typescript.node-modules") })
class VitestRunnerSpikeSpec extends AbstractTypeScriptTypeElementSpec {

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
        expect(inject(ApplicationContext).isRunning()).toBe(true);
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

    // What takes Vitest's own TestRunner, or the vitest module itself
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

    void "assertions are counted, soft failures collected and snapshots written, as Vitest's TestRunner does it"() {
        given:
        ApplicationContext context = buildContext(
            ["app/greeter.ts": GREETER, "app/whole.test.ts": WHOLE_MODULE_TESTS],
            [:],
            [:])
        when:
        VitestReport report = VitestRun.report(context, ["/app/whole.test.js"])
        Map<String, String> written = report.snapshots()
        Map<String, VitestReport.Test> byName = report.tests().collectEntries { [(it.name()): it] }

        then: "timers the test moves, and an assertion that is tried again until it holds"
        byName["has fake timers"].state == "pass"
        byName["polls"].state == "pass"

        and: "every soft assertion that failed is reported, not only the first"
        byName["collects soft failures"].state == "fail"
        byName["collects soft failures"].failures*.message == ["expected 1 to be 2 // Object.is equality", "expected 2 to be 3 // Object.is equality"]

        and: "the number of assertions a test announced is checked when it ends, which Vitest's TestRunner does"
        byName["counts assertions"].state == "fail"
        byName["counts assertions"].failures[0].message == "expected number of assertions to be 2, but got 1"

        and: "a snapshot is written through the environment the run supplies, where Java can keep it as a file"
        byName["matches a snapshot"].state == "pass"
        written.keySet() == ["/app/__snapshots__/whole.test.ts.snap"] as Set
        written.values().first().contains('exports[`the vitest module > matches a snapshot 1`]')
        written.values().first().contains('"title": "Dune"')

        and: "a call of vi.mock inside a test reaches the mocker, and replaces nothing: the build has a file wait for the calls that are its statements (ModuleMocksSpec)"
        byName["mocks a module"].state == "pass"

        cleanup:
        context?.close()
    }

    void "a snapshot is kept as a file beside the TypeScript source of its test file, and checked against it"() {
        given: "four test files that match one snapshot, each run as snapshots are updated in one way, and nothing else: the run time starts for test files alone"
        String test = '''\
import { expect, it } from "vitest";

it("matches", () => {
    expect({ title: "Dune" }).toMatchSnapshot();
});
'''
        ApplicationContext context = buildContext(
            ["app/none.test.ts": test, "app/new.test.ts": test, "app/changed.test.ts": test, "app/all.test.ts": test,
             "app/kept.test.ts": test, "app/strict.test.ts": test, "app/pruned.test.ts": test],
            [:],
            [:])
        Path sources = Files.createTempDirectory("vitest-sources")
        Path snapshots = sources.resolve("app/__snapshots__")
        Closure<VitestReport.Test> run = { String name, String update ->
            VitestRun.report(context, ["/app/${name}.test.js".toString()], sources, update).tests()[0]
        }

        when: "a snapshot that was not kept, where none is written, as on a server of continuous integration"
        VitestReport.Test missing = run("none", "none")

        then: "the test fails, and no file is written"
        missing.state == "fail"
        !Files.exists(snapshots.resolve("none.test.ts.snap"))

        when: "a snapshot that was not kept, where new ones are written"
        VitestReport.Test written = run("new", "new")
        String kept = Files.readString(snapshots.resolve("new.test.ts.snap"))

        then: "the file is written in __snapshots__ beside the source, named after it as Vitest names it on Node"
        written.state == "pass"
        kept.contains('exports[`matches 1`]')
        kept.contains('"title": "Dune"')

        when: "a kept file that says something else"
        Files.writeString(snapshots.resolve("changed.test.ts.snap"), kept.replace("Dune", "Emma"))
        Files.writeString(snapshots.resolve("all.test.ts.snap"), kept.replace("Dune", "Emma"))
        VitestReport.Test changed = run("changed", "new")

        then: "the test fails with the difference, and the file is left as it was"
        changed.state == "fail"
        changed.failures[0].message.contains("Snapshot `matches 1` mismatched")
        Files.readString(snapshots.resolve("changed.test.ts.snap")).contains("Emma")

        when: "every snapshot is written again"
        VitestReport.Test rewritten = run("all", "all")

        then:
        rewritten.state == "pass"
        Files.readString(snapshots.resolve("all.test.ts.snap")) == kept

        when: "a kept file with a snapshot no test checks any more, run as each update says"
        String obsolete = kept + '\nexports[`removed 1`] = `"gone"`;\n'
        ["kept", "strict", "pruned"].each { Files.writeString(snapshots.resolve("${it}.test.ts.snap".toString()), obsolete) }
        VitestReport keptReport = VitestRun.report(context, ["/app/kept.test.js"], sources, "new")
        VitestReport strictReport = VitestRun.report(context, ["/app/strict.test.js"], sources, "none")
        VitestReport prunedReport = VitestRun.report(context, ["/app/pruned.test.js"], sources, "all")

        then: "where new ones are written it is kept, and reported as obsolete by the source of the test file"
        keptReport.tests()*.state == ["pass"]
        keptReport.obsolete() == ["/app/kept.test.ts": ["removed 1"]]
        Files.readString(snapshots.resolve("kept.test.ts.snap")).contains("removed 1")

        and: "where none is written the file fails, as Vitest fails it, beside its test that passed"
        strictReport.tests()*.state == ["pass", "fail"]
        strictReport.tests()[1].name == "/app/strict.test.js"
        strictReport.tests()[1].failures[0].message.contains("Obsolete snapshots found")
        strictReport.tests()[1].failures[0].message.contains("removed 1")

        and: "where every one is written it is removed"
        prunedReport.tests()*.state == ["pass"]
        prunedReport.obsolete() == [:]
        Files.readString(snapshots.resolve("pruned.test.ts.snap")) == kept

        when: "an update Vitest does not know"
        run("new", "sometimes")

        then:
        IllegalArgumentException refused = thrown()
        refused.message.contains("sometimes")

        cleanup:
        context?.close()
        sources?.toFile()?.deleteDir()
    }

    void "a test file is checked against the declarations of the vitest package"() {
        when: "a matcher Vitest does not have, a spy on a method the bean does not have, and a fixture that is not there"
        buildContext(
            ["app/greeter.ts": GREETER, "app/wrong.test.ts": '''\
import { expect, it, vi } from "vitest";
import { inject, test } from "micronaut/test";
import { Greeter } from "./greeter";

it("is not written for Vitest", () => {
    expect(1).toBeAtLeastAsGreatAs(2);
    vi.spyOn(inject(Greeter), "shout");
});

test("asks for what is not there", ({ context }) => {
    expect(context).toBeDefined();
});
'''],
            [:],
            [:])

        then:
        TypeScriptCompilationException refused = thrown()
        refused.errors.size() == 3
        refused.errors.any { it.contains("wrong.test.ts(6,") && it.contains("'toBeAtLeastAsGreatAs' does not exist on type 'Assertion<void, number>'") }
        refused.errors.any { it.contains("wrong.test.ts(7,") && it.contains("No overload matches this call") }
        refused.errors.any { it.contains("wrong.test.ts(10,") && it.contains("'context' does not exist on type 'TestContext & {") }
    }

    void "a bean directly under the source directory is refused with the file and what to do"() {
        when: "a bean is in no directory, and so in no package"
        List<String> errors = buildErrors("", '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Top {
}
''')

        then:
        errors.size() == 1
        errors[0].contains(".ts:4: Micronaut beans cannot be in the default package: the class Top is in a file directly under the source directory. "
            + "Move the file into a directory below it")
    }

    void "a test file written against Vitest runs on Vitest's runner, with beans of the application"() {
        given:
        ApplicationContext context = buildContext(
            ["app/greeter.ts": GREETER, "app/greeter.test.ts": TESTS],
            [:],
            [:])
        JsRuntime runtime = context.getBean(JsRuntime)

        when: "the file is run on an event loop of the application"
        List<VitestReport.Test> tests = VitestRun.report(context, ["/app/greeter.test.js"]).tests()
        Map<String, VitestReport.Test> byName = tests.collectEntries { [(it.name()): it] }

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
        byName["never ends"].failures[0].message.contains("timed out in 50ms")

        and: "a Java exception fails the test with its message, which Vitest reads through what it gives as JSON"
        byName["is thrown a Java exception"].failures[0].message.contains("The application has no bean of the class Unknown")
        !byName["is thrown a Java exception"].failures[0].message.contains("Failed to fully serialize error")

        and: "a failed assertion comes with the difference Vitest prints"
        VitestReport.Failure compared = byName["compares objects"].failures[0]
        compared.name == "AssertionError"
        compared.diff.contains("-     3,")
        compared.diff.contains("+     2,")

        and: "a failure names the line of the TypeScript source"
        StackTraceElement[] frames = runtime.stackTrace(compared.stack())
        frames.find { it.fileName == "app/greeter.test.ts" }?.lineNumber == TESTS.readLines().findIndexOf { it.contains("pages: [1, 3]") } + 1
        VitestReport.Failure thrown = byName["throws after an await"].failures[0]
        thrown.message == "thrown by the test"
        runtime.stackTrace(thrown.stack()).find { it.fileName == "app/greeter.test.ts" }?.lineNumber == TESTS.readLines().findIndexOf { it.contains('new Error("thrown by the test")') } + 1

        cleanup:
        context?.close()
    }

    void "each Vitest test file runs in an isolated JavaScript context without leaking mocks, module state, or globals"() {
        given:
        ApplicationContext context = buildContext(
            [
                "app/dep.ts": '''\
export let calls = 0;
export function label(): string {
    calls++;
    return `real-${calls}`;
}
''',
                "app/first.test.ts": '''\
import { expect, test } from "vitest";
import { label } from "./dep";

(globalThis as Record<string, unknown>).__leakedAcrossFiles = "from-first";

test("uses the real module and increments its state", () => {
    expect(label()).toBe("real-1");
});
''',
                "app/second.test.ts": '''\
import { expect, test, vi } from "vitest";
import { label } from "./dep";

vi.mock("./dep", () => ({
    label: () => "mocked"
}));

test("can mock a module another file already imported and sees no leaked globals", () => {
    expect((globalThis as Record<string, unknown>).__leakedAcrossFiles).toBeUndefined();
    expect(label()).toBe("mocked");
});
'''
            ],
            [:],
            [:])

        when: "both files run in the same application context, and the first file runs a second time"
        VitestReport combined = VitestRun.report(context, ["/app/first.test.js", "/app/second.test.js"])
        VitestReport rerun = VitestRun.report(context, ["/app/first.test.js"])

        then: "every test passes with fresh per-file isolation"
        combined.tests()*.state == ["pass", "pass"]
        rerun.tests()*.state == ["pass"]

        cleanup:
        context?.close()
    }
}
