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
package io.micronaut.context.typescript;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the main module of an application: what it is called with, what it may wait for, and what it answers.
 */
// public, so that the JavaScript of a test finds its methods
public class JsMainTest {

    private static Integer run(String module, String... args) {
        return JsMain.run(new JsModuleFileSystem().module(JsMain.MODULE, module), JsMainTest.class.getClassLoader(), args);
    }

    /**
     * @param value A value
     * @return A stage that another thread completes with the value, a little later
     */
    public static CompletableFuture<Integer> later(int value) {
        return CompletableFuture.supplyAsync(() -> value, CompletableFuture.delayedExecutor(30, TimeUnit.MILLISECONDS));
    }

    /**
     * @return A stage that another thread fails, a little later
     */
    public static CompletableFuture<Integer> refused() {
        return CompletableFuture.supplyAsync(() -> {
            throw new IllegalStateException("refused");
        }, CompletableFuture.delayedExecutor(30, TimeUnit.MILLISECONDS));
    }

    @Test
    void theDefaultExportIsCalledWithTheArgumentsAndANumberItReturnsIsTheStatus() {
        assertEquals(2, run("export default function main(args) { return args.length; }", "-micronaut.server.port=8081", "--verbose"));
        assertEquals(7, run("export default (args) => Number(args[0].substring(1));", "-7"));
    }

    @Test
    void aModuleWithoutADefaultExportIsEvaluatedAndAsksForNoStatus() {
        System.clearProperty("micronaut.typescript.main.test");
        assertNull(run("Java.type('java.lang.System').setProperty('micronaut.typescript.main.test', process.platform);"));
        assertEquals(JsProcess.platform(), System.getProperty("micronaut.typescript.main.test"));
        System.clearProperty("micronaut.typescript.main.test");
    }

    @Test
    void aFunctionThatReturnsNothingAsksForNoStatus() {
        assertNull(run("export default function main() { }"));
        assertNull(run("export default async function main() { }"));
    }

    @Test
    void anAwaitOfWhatAJavaCallReturnsWaitsForItOnTheThread() {
        // as the build emits an await, with the calls that keep a context where there is an event loop
        assertEquals(42, run("""
            const Later = Java.type('io.micronaut.context.typescript.JsMainTest');
            export default async function main() {
                const C = __micronautContext(); let B;
                try {
                    const first = __micronautValue(await __micronautValue(Later.later(40), B && (B = B())), B = __micronautResume(C));
                    const second = await Later.later(2);
                    return first + second;
                } finally { B && B(); }
            }
            """));
    }

    @Test
    void aJavaCallThatFailsRejectsWhatAwaitsIt() {
        assertEquals(3, run("""
            const Later = Java.type('io.micronaut.context.typescript.JsMainTest');
            export default async function main() {
                try {
                    await Later.refused();
                    return 0;
                } catch (e) {
                    return String(e.getMessage()) === 'refused' ? 3 : 4;
                }
            }
            """));
    }

    @Test
    void whatAJavaCallReturnsIsCaughtAndEndedAsAPromiseIs() {
        assertEquals(43, run("""
            const Later = Java.type('io.micronaut.context.typescript.JsMainTest');
            export default async function main() {
                let ended = 0;
                const first = await Later.later(40).finally(() => { ended++; });
                return first + ended + await Later.refused().catch(() => 2);
            }
            """));
    }

    @Test
    void aContextIsStartedAndAskedAndClosed() {
        assertEquals(0, run("""
            const ApplicationContext = Java.type('io.micronaut.context.ApplicationContext');
            const JavaString = Java.type('java.lang.String');
            export default function main(args) {
                const context = ApplicationContext.builder().properties({ 'greeting.word': args[0] }).start();
                try {
                    return context.getProperty('greeting.word', JavaString.class).get() === 'Howdy' ? 0 : 1;
                } finally {
                    context.close();
                }
            }
            """, "Howdy"));
    }

    @Test
    void aPromiseThatNothingHandlesIsReportedAndOneThatIsHandledIsNot() {
        PrintStream original = System.err;
        ByteArrayOutputStream written = new ByteArrayOutputStream();
        System.setErr(new PrintStream(written, true, StandardCharsets.UTF_8));
        try {
            assertEquals(3, run("""
                const fail = async (message) => { throw new Error(message); };
                export default async function main() {
                    fail('lost');
                    fail('caught').catch(() => undefined);
                    try {
                        await fail('awaited');
                    } catch {
                        return 3;
                    }
                }
                """));
            assertThrows(IllegalStateException.class, () -> run("export default async function main() { throw new Error('returned'); }"));
            assertThrows(IllegalStateException.class, () -> run("await null; throw new Error('of the module');"));
        } finally {
            System.setErr(original);
        }
        List<String> lines = written.toString(StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("Uncaught")).toList();
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("Uncaught in main.ts: ") && lines.get(0).endsWith("Error: lost"), lines.toString());
    }

    @Test
    void aMainThatFailsSaysSoAndWhatItMayDo() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> run("export default function main() { throw new Error('no port'); }"));
        assertTrue(thrown.getMessage().startsWith("main.ts failed: Error: no port"), thrown.getMessage());
        IllegalStateException rejected = assertThrows(IllegalStateException.class, () -> run("export default async function main() { throw new Error('later'); }"));
        assertTrue(rejected.getMessage().contains("later"), rejected.getMessage());
        IllegalStateException missing = assertThrows(IllegalStateException.class, () -> run("import { Greeter } from './hello/hello'; export default () => 0;"));
        assertTrue(missing.getMessage().contains("imports the Java API and no module of the application"), missing.getMessage());
    }

    @Test
    void aPromiseThatNothingSettlesIsSaid() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> run("export default () => new Promise(() => { });"));
        assertTrue(thrown.getMessage().startsWith("main.ts returned a promise that nothing settled"), thrown.getMessage());
    }
}
