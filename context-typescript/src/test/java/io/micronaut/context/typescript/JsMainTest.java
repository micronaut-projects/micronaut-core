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

import io.micronaut.context.typescript.fixture.MainCommand;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
     * @param value A value
     * @return A publisher of it, which another thread publishes a little later
     */
    public static Publisher<Integer> published(int value) {
        return Mono.delay(Duration.ofMillis(30)).map(ignored -> value);
    }

    /**
     * @param type A Java type
     * @return How long its name is
     */
    public static int nameLength(Class<?> type) {
        return type.getName().length();
    }

    /**
     * @param value A value
     * @return Whether it is the Java type of the command
     */
    public static boolean isCommand(Object value) {
        return value == MainCommand.class;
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
        assertTrue(missing.getMessage().contains("a class of the application only to name it to Java"), missing.getMessage());
    }

    @Test
    void aClassOfTheApplicationIsHandedToJavaAsItsJavaType() {
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/io/micronaut/context/typescript/fixture/commands.js", """
                class MainCommand { }
                class Unknown { }
                export { Unknown, MainCommand as Command };
                """)
            .module("/other/commands.js", "export { Command } from '../io/micronaut/context/typescript/fixture/commands.js';")
            .module("/other/failing.js", "throw new Error('of a module that nothing needs');")
            .module(JsMain.MODULE, """
                import { Command, Unknown } from './io/micronaut/context/typescript/fixture/commands.js';
                const Test = Java.type('io.micronaut.context.typescript.JsMainTest');
                export default async function main(args) {
                    switch (args[0]) {
                        case 'exported again': {
                            const failed = await import('./other/failing.js').then(() => 0, () => 1);
                            return failed + Test.nameLength((await import('./other/commands.js')).Command);
                        }
                        case 'class': return Test.nameLength(Command);
                        case 'object': return Test.isCommand(Command) && !Test.isCommand(Unknown) && !Test.isCommand({}) ? 1 : 0;
                        default: return Test.nameLength(Unknown);
                    }
                }
                """);
        ClassLoader loader = JsMainTest.class.getClassLoader();
        assertEquals(MainCommand.class.getName().length(), JsMain.run(modules, loader, new String[] {"class"}));
        assertEquals(1, JsMain.run(modules, loader, new String[] {"object"}));
        // from a module that exports it again, where another could not be loaded
        assertEquals(MainCommand.class.getName().length() + 1, JsMain.run(modules, loader, new String[] {"exported again"}));
        // the build wrote no Java type for it
        assertThrows(IllegalStateException.class, () -> JsMain.run(modules, loader, new String[] {"unknown"}));
    }

    @Test
    void aModuleOfTheApplicationIsLoadedWithWhatTheBuildWritesIntoIt() {
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/app/closing.js", """
                import { AsyncLocalStorage } from 'node:async_hooks';
                const Exception = Java.type('java.lang.Exception');
                export const storage = new AsyncLocalStorage();
                export class Closing extends __micronautJavaBase(Exception) { }
                export class Limits { }
                typeof __micronautJavaType === "function" && __micronautJavaType(Limits, "java.lang.Runnable");
                """)
            .module(JsMain.MODULE, """
                import { Closing, Limits, storage } from './app/closing.js';
                const Test = Java.type('io.micronaut.context.typescript.JsMainTest');
                export default async function main() {
                    let caught = 0;
                    try {
                        new Closing();
                    } catch (e) {
                        caught = String(__micronautCaught(e).message).includes('An object of Closing') ? 1 : 0;
                    }
                    const item = await __micronautSingle(Test.published(20));
                    return Test.nameLength(Limits) + caught + item + storage.run(300, () => storage.getStore()) + await __micronautSingle(4000);
                }
                """);
        assertEquals(Runnable.class.getName().length() + 4321, JsMain.run(modules, JsMainTest.class.getClassLoader(), new String[0]));
    }

    @Test
    void aPromiseThatNothingSettlesIsSaid() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> run("export default () => new Promise(() => { });"));
        assertTrue(thrown.getMessage().startsWith("main.ts returned a promise that nothing settled"), thrown.getMessage());
    }
}
