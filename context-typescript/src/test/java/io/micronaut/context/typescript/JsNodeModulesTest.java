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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The modules of Node.js that are written for the run time, imported with the {@code node:} scheme and by their bare
 * names, and what an import of a module of Node.js that is not there says.
 */
class JsNodeModulesTest extends AbstractJsApiTest {

    private static final String EXPECTED = "node-modules.txt";

    private JsBean bean;

    @BeforeEach
    void module() {
        bean = bean("node-modules.js", "NodeModules");
    }

    @Test
    void anEmitterCallsItsListenersAsTheOneOfNodeDoes() throws Exception {
        assertReturns(bean, EXPECTED, "events");
        assertReturns(bean, EXPECTED, "onceResolves");
    }

    @Test
    void aBufferReadsAndWritesTextAndNumbers() throws Exception {
        assertReturns(bean, EXPECTED, "buffers");
    }

    @Test
    void pathsAreThoseOfPosix() throws Exception {
        assertReturns(bean, EXPECTED, "paths");
    }

    @Test
    void valuesAreInspectedAndFormattedAsNodeWritesThem() throws Exception {
        assertReturns(bean, EXPECTED, "utilities");
        assertReturns(bean, EXPECTED, "promises");
    }

    @Test
    void assertionsThrowAnErrorThatHoldsWhatWasCompared() throws Exception {
        assertReturns(bean, EXPECTED, "assertions");
        assertReturns(bean, EXPECTED, "rejections");
    }

    @Test
    void aModuleOfNodeThatIsNotThereNamesWhatToUseInstead() throws Exception {
        String[] messages = bean.callAsync("unsupported", STRING).get(30, TimeUnit.SECONDS).split("\n");

        String none = "of Node.js is not supported: Micronaut runs TypeScript on GraalJS, without Node.js, and has only node:async_hooks, node:events, node:buffer, node:path, node:util "
            + "and node:assert, each as a subset. Use ";
        assertEquals("The module node:fs " + none + "the ResourceLoader of Micronaut, imported from java:io.micronaut.core.io, or java.nio.file.Files, imported from "
            + "java:java.nio.file instead", messages[0]);
        // the bare name is the same module, and a module of a module is told the same
        assertEquals(messages[0], messages[1]);
        assertEquals(messages[0].replace("node:fs ", "node:fs/promises "), messages[2]);
        assertEquals("The module node:http " + none + "a controller of Micronaut to serve requests, and the global fetch or the HttpClient of Micronaut to send them instead",
            messages[3]);
        assertEquals("The module node:net " + none + "the classes of java.net or of Netty, imported with the java: scheme instead", messages[4]);
        assertEquals("The module node:child_process " + none + "java.lang.ProcessBuilder, imported from java:java.lang instead", messages[5]);
        assertEquals("The module node:crypto " + none + "the global crypto of the Web Crypto API, crypto.subtle included, or java.security, imported with the java: scheme instead",
            messages[6]);
        assertEquals("The module node:worker_threads " + none + "@ExecuteOn, which runs a method in a worker context of an executor instead", messages[7]);
        // a name Node.js does not know either
        assertEquals("The module node:nothing " + none + "the Java API of Micronaut or of the JDK, imported with the java: scheme instead", messages[8]);
        // and a path of the application that ends as a module of Node.js is named is a path
        assertEquals("Cannot find module '/app/test' imported from /app/node-modules.js", messages[9]);
    }

    @Test
    void aModuleThatImportsFromAModuleOfNodeThatIsNotThereDoesNotLoad() {
        modules.module("/app/reads.js", "import { readFile } from 'node:fs'; export class Reads { run() { return typeof readFile; } }");

        RuntimeException refused = assertThrows(RuntimeException.class, () -> new JsBean(group, "/app/reads.js", "Reads").call("run", STRING));

        assertTrue(String.valueOf(refused.getMessage()).contains("The module node:fs of Node.js is not supported"), refused.toString());
    }

    @Test
    void aPackageOfTheNameOfAModuleOfNodeIsThePackage() throws Exception {
        modules.packageImport("events", "/node_modules/events/index.mjs")
            .module("/node_modules/events/index.mjs", "export const from = 'the package';")
            .module("/app/both.js", """
                import { from } from "events";
                import { EventEmitter } from "node:events";
                export class Both { run() { return from + " " + typeof EventEmitter; } }
                """);

        // a package that is installed under the name is what the bare name means, and the scheme means the module of the run time
        assertEquals("the package function", new JsBean(group, "/app/both.js", "Both").call("run", STRING));
    }

    @Test
    void theBuildDeclaresTheModulesTheRunTimeHas() {
        // the compiler is told of a module, and a file in the CommonJS format is given it, where the run time has it
        assertEquals(new java.util.TreeSet<>(JsNodeModules.names()), new java.util.TreeSet<>(io.micronaut.typescript.typings.NodeTypings.MODULES));
    }

    @Test
    void aModuleOfTheApplicationOfTheNameOfAModuleOfNodeThatIsNotThereIsFound() {
        modules.module("/os.js", "export const name = 'the application';")
            .module("/app/asks.js", "import { name } from 'os'; export class Asks { run() { return name; } }");

        assertEquals("the application", new JsBean(group, "/app/asks.js", "Asks").call("run", STRING));
    }

    @Test
    void aModuleImportedBothWaysAndLaterIsOneModule() throws Exception {
        modules.module("/app/same.js", """
            import first, { EventEmitter } from "node:events";
            import second from "events";
            import * as schemed from "node:util";
            import * as bare from "util";
            export class Same {
                async run() {
                    const later = await import("node:events");
                    const bareLater = await import("events");
                    return [first === second, later.default === first, bareLater.EventEmitter === EventEmitter, schemed.inspect === bare.inspect].join(" ");
                }
            }
            """);

        assertEquals("true true true true", new JsBean(group, "/app/same.js", "Same").callAsync("run", STRING).get(30, TimeUnit.SECONDS));
    }

    @Test
    void anErrorOfAModuleOfNodeNamesTheModuleInItsStack() {
        modules.module("/app/throws.js", """
            import { EventEmitter } from "node:events";
            export class Throws { run() { return new EventEmitter().on("x", "no function"); } }
            """);

        ExecutionException failed = assertThrows(ExecutionException.class, () -> new JsBean(group, "/app/throws.js", "Throws").callAsync("run", STRING).get(30, TimeUnit.SECONDS));

        StackTraceElement[] frames = failed.getCause().getStackTrace();
        assertTrue(frames.length > 1 && "node:events".equals(frames[0].getFileName()) && frames[0].getLineNumber() > 0, java.util.Arrays.toString(frames));
    }
}
