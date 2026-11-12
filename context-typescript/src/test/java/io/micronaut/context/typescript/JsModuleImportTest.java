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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A module of an application imports another one as TypeScript writes the import, without an extension, and an
 * object that is kept on one event loop is the same object for every call.
 */
class JsModuleImportTest {

    private static final int LOOPS = 3;
    private static final PolyglotValueConverter<Integer> INT = Value::asInt;
    private static final PolyglotValueConverter<String> STRING = Value::asString;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(LOOPS, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/app/shelf.js", """
                import { label } from "./labels";
                import { width } from "./parts";
                import { depth } from "../shared/sizes.js";
                export class Shelf {
                    count = 0;
                    describe() { return label("shelf") + " " + width + "x" + depth; }
                    add() { return ++this.count; }
                    missing() { return import("./nowhere"); }
                }
                """)
            .module("/app/labels.js", "export function label(name) { return `[${name}]`; }")
            .module("/app/parts/index.js", "export const width = 80;")
            .module("/shared/sizes.js", "export const depth = 30;");
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void anImportWithoutAnExtensionIsTheModuleOrTheIndexOfADirectory() {
        JsBean bean = new JsBean(group, "/app/shelf.js", "Shelf");

        assertEquals("[shelf] 80x30", bean.call("describe", STRING));
        // a module that is not there is still reported by the name the import gave it
        RuntimeException missing = assertThrows(RuntimeException.class,
            () -> bean.callAsync("missing", STRING).join());
        assertTrue(String.valueOf(missing.getCause() == null ? missing.getMessage() : missing.getCause().getMessage()).contains("nowhere"), missing.toString());
    }

    @Test
    void anObjectKeptOnOneLoopIsTheSameObjectForEveryCall() {
        // the object of a bean is one per loop, so calls from another thread count on each loop in turn
        JsBean spread = new JsBean(group, "/app/shelf.js", "Shelf");
        List<Integer> counts = new ArrayList<>();
        for (int i = 0; i < 2 * LOOPS; i++) {
            counts.add(spread.call("add", INT));
        }
        assertEquals(List.of(1, 1, 1, 2, 2, 2), counts);

        // the object of a test stays where it is, and counts on
        JsBean kept = new JsBean(group, "/app/shelf.js", "Shelf").onOneLoop();
        counts.clear();
        for (int i = 0; i < 2 * LOOPS; i++) {
            counts.add(kept.call("add", INT));
        }
        assertEquals(List.of(1, 2, 3, 4, 5, 6), counts);
    }
}
