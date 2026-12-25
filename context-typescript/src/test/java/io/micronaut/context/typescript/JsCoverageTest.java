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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lines of the TypeScript sources an engine ran, from what the coverage tool of GraalVM counted of the JavaScript.
 */
class JsCoverageTest {

    private static final PolyglotValueConverter<Integer> INT = Value::asInt;

    // what a compiler emits for a class of twelve lines, and the build's table of the lines it was emitted for:
    // the source, then for each line of the JavaScript the columns at which a line of the source starts
    private static final String MODULE = """
        const helper = (value) => value;
        export class Priced {
            price(sku) {
                if (sku === "salt") {
                    return helper(120);
                }
                return 0;
            }
            unused() {
                return 1;
            }
        }
        """;
    private static final String LINES = "shop/priced.ts\n\n0:3\n4:5\n8:6\n12:7\n8:8\n8:9\n4:10\n4:11\n8:12\n4:13\n0:14\n";

    @TempDir
    Path directory;

    @Test
    void theLinesOfTheSourceThatRanAreWrittenWhenTheEngineCloses() throws Exception {
        JsCoverage coverage = JsCoverage.in(directory.resolve("reports").toString());
        assertNotNull(coverage);
        Engine engine = coverage.build(Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false"));
        EventLoopGroup netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem();
        modules.module("/shop/priced.js", MODULE);
        modules.sourceLines("/shop/priced.js", LINES);
        // a module that has no table, as one of an npm package: none of its lines is a line of a source
        modules.module("/node_modules/tax/index.js", "export class Tax {\n    of(cents) {\n        return cents / 5;\n    }\n}\n");
        JsEventLoopGroup group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
        try {
            assertEquals(120, new JsBean(group, "/shop/priced.js", "Priced").callAsync("price", INT, "salt").get(30, TimeUnit.SECONDS));
            assertEquals(24, new JsBean(group, "/node_modules/tax/index.js", "Tax").callAsync("of", INT, 120).get(30, TimeUnit.SECONDS));
        } finally {
            group.close();
            netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
            engine.close();
        }

        Path report = coverage.write(modules::sourceLines, modules::emitted);

        assertNotNull(report);
        List<String> lines = Files.readAllLines(report);
        assertEquals(1, lines.stream().filter(line -> line.startsWith("SF:")).count(), lines.toString());
        assertTrue(lines.contains("SF:shop/priced.ts"), lines.toString());
        // the lines of the method that ran, by their numbers in the source: the branch taken, and not the return after it
        assertTrue(lines.contains("DA:6,1"), lines.toString());
        assertTrue(lines.contains("DA:7,1"), lines.toString());
        assertTrue(lines.contains("DA:9,0"), lines.toString());
        // and of the method that did not
        assertTrue(lines.contains("DA:12,0"), lines.toString());
        // the line the build wrote before the class is a line of no source
        assertTrue(lines.stream().noneMatch(line -> line.startsWith("DA:1,") || line.startsWith("DA:0,")), lines.toString());
        // nothing is left in the directory but the report
        try (Stream<Path> files = Files.list(directory.resolve("reports"))) {
            assertEquals(List.of(report), files.toList());
        }
    }

    @Test
    void aMethodSomethingElseProvidesIsNoLineAndNoFunctionOfTheReport() {
        String module = """
            import { provided } from "micronaut";
            export class Notes {
                list(owner) {
                    return provided();
                }
                count(owner) {
                    return provided() + 1;
                }
            }
            """;
        JsSourceLines table = JsSourceLines.parse("notes/note.ts\n0:1\n0:3\n4:5\n8:6\n4:7\n4:8\n8:9\n4:10\n0:11\n");
        String report = JsCoverage.typeScript("""
            TN:
            SF:/notes/note.js
            FN:3,list
            FN:6,count
            FNDA:0,list
            FNDA:0,count
            DA:2,1
            DA:4,0
            DA:7,0
            end_of_record
            """, path -> table, path -> module);

        assertEquals("""
            TN:
            SF:notes/note.ts
            FN:8,count@8
            FNDA:0,count@8
            FNF:1
            FNH:0
            DA:3,1
            DA:9,0
            LF:2
            LH:1
            end_of_record
            """, report);
        // without the module there is nothing to tell such a body by, and its line is one that did not run
        assertTrue(JsCoverage.typeScript("TN:\nSF:/notes/note.js\nDA:4,0\nend_of_record\n", path -> table, path -> null).contains("DA:6,0"));
    }

    @Test
    void functionsOfOneNameAreTwoFunctionsOfTheReport() {
        // two classes of a source each with a method get: the first is called, the second is not
        JsSourceLines table = JsSourceLines.parse("shop/repositories.ts\n0:2\n0:3\n0:6\n0:7\n");
        String report = JsCoverage.typeScript("""
            TN:
            SF:/shop/repositories.js
            FN:1,get
            FN:3,get
            FNDA:5,get
            FNDA:0,get
            DA:2,5
            DA:4,0
            end_of_record
            """, path -> table, path -> null);

        assertEquals("""
            TN:
            SF:shop/repositories.ts
            FN:2,get@2
            FN:6,get@6
            FNDA:5,get@2
            FNDA:0,get@6
            FNF:2
            FNH:1
            DA:3,5
            DA:7,0
            LF:2
            LH:1
            end_of_record
            """, report);
    }

    @Test
    void functionsOfOneNameAtOneLineOfTheSourceAreTwoFunctionsOfTheReport() {
        // two classes written on one line of the source, each with a method get
        JsSourceLines table = JsSourceLines.parse("shop/repositories.ts\n0:1\n0:1\n");
        String report = JsCoverage.typeScript("""
            TN:
            SF:/shop/repositories.js
            FN:1,get
            FN:2,get
            FNDA:0,get
            FNDA:3,get
            DA:1,3
            end_of_record
            """, path -> table, path -> null);

        assertEquals("""
            TN:
            SF:shop/repositories.ts
            FN:1,get@1
            FN:1,get@1.2
            FNDA:0,get@1
            FNDA:3,get@1.2
            FNF:2
            FNH:1
            DA:1,3
            LF:1
            LH:1
            end_of_record
            """, report);
    }

    @Test
    void functionsOfOneNameAtOneLineOfTheSourceAreToldApartByWhereTheModuleHasThem() {
        // two classes written on one line of the source, each with a method get, of which the first runs: the second
        // record lists the two the other way round
        JsSourceLines table = JsSourceLines.parse("shop/repositories.ts\n0:1\n0:1\n0:1\n");
        String report = JsCoverage.typeScript("""
            TN:
            SF:/shop/repositories.js
            FN:1,get
            FN:3,get
            FNDA:2,get
            FNDA:0,get
            DA:1,2
            end_of_record
            TN:
            SF:/shop/repositories.copy.js
            FN:3,get
            FN:1,get
            FNDA:0,get
            FNDA:4,get
            DA:1,4
            end_of_record
            """, path -> table, path -> null);

        assertEquals("""
            TN:
            SF:shop/repositories.ts
            FN:1,get@1
            FN:1,get@1.2
            FNDA:4,get@1
            FNDA:0,get@1.2
            FNF:2
            FNH:1
            DA:1,4
            LF:1
            LH:1
            end_of_record
            """, report);
    }

    @Test
    void functionsOfOneNameAreAddedUpByTheLineOfTheSourceTheyAreDeclaredAt() {
        // the source loaded as two modules, the second of which lists its two methods get the other way round: the
        // second method is called there, and the first nowhere
        JsSourceLines first = JsSourceLines.parse("shop/repositories.ts\n0:2\n0:3\n0:6\n0:7\n");
        JsSourceLines second = JsSourceLines.parse("shop/repositories.ts\n0:6\n0:7\n0:2\n0:3\n");
        String report = JsCoverage.typeScript("""
            TN:
            SF:/shop/repositories.js
            FN:1,get
            FN:3,get
            FNDA:0,get
            FNDA:0,get
            DA:2,0
            DA:4,0
            end_of_record
            TN:
            SF:/shop/repositories.copy.js
            FN:1,get
            FN:3,get
            FNDA:4,get
            FNDA:0,get
            DA:2,4
            DA:4,0
            end_of_record
            """, path -> path.contains("copy") ? second : first, path -> null);

        assertEquals("""
            TN:
            SF:shop/repositories.ts
            FN:2,get@2
            FN:6,get@6
            FNDA:0,get@2
            FNDA:4,get@6
            FNF:2
            FNH:1
            DA:3,0
            DA:7,4
            LF:2
            LH:1
            end_of_record
            """, report);
    }

    @Test
    void aLineOfTheSourceRanWhereAnyLineEmittedForItDid() {
        JsSourceLines table = JsSourceLines.parse("shop/orders.ts\n0:4\n0:4 20:5\n\n4:7\n4:7\n");
        String report = JsCoverage.typeScript("""
            TN:
            SN:orders.js
            SF:/shop/orders.js
            FN:1,place
            FN:1,:module:eval
            FN:3,__helper
            FNDA:2,place
            FNDA:1,:module:eval
            FNDA:9,__helper
            FNF:3
            FNH:3
            DA:1,2
            DA:2,0
            DA:3,9
            DA:4,0
            DA:5,3
            LF:5
            LH:3
            end_of_record
            TN:
            SF:/node_modules/vitest/dist/index.js
            DA:1,1
            LF:1
            LH:1
            end_of_record
            """, path -> path.equals("/shop/orders.js") ? table : null, path -> null);

        assertEquals("""
            TN:
            SF:shop/orders.ts
            FN:4,place@4
            FNDA:2,place@4
            FNF:1
            FNH:1
            DA:4,2
            DA:5,0
            DA:7,3
            LF:3
            LH:2
            end_of_record
            """, report);
        assertEquals("", JsCoverage.typeScript("TN:\nSF:/node_modules/vitest/dist/index.js\nDA:1,1\nend_of_record\n", path -> null, path -> null));
        assertNull(JsCoverage.in(null));
    }
}
