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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * An event loop that runs a module of the test resources: a class whose methods each try one part of an API and
 * return what they saw as JSON. What a method is expected to return is kept in a file beside the module, a line for
 * each method: its name, a space, and the JSON.
 */
abstract class AbstractJsApiTest {

    static final PolyglotValueConverter<String> STRING = Value::asString;

    Engine engine;
    EventLoopGroup netty;
    JsModuleFileSystem modules;
    JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        modules = new JsModuleFileSystem();
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    /**
     * @param resource The module, a file beside this class
     * @param exportName The class it exports
     * @return What calls the methods of the class
     */
    JsBean bean(String resource, String exportName) {
        modules.module("/app/" + resource, resource(resource));
        return new JsBean(group, "/app/" + resource, exportName);
    }

    /**
     * Calls a method and compares what it returns with the line of its name in the file of expected results.
     *
     * @param bean The class
     * @param expected The file of expected results
     * @param method The method, which may be asynchronous
     */
    void assertReturns(JsBean bean, String expected, String method) throws Exception {
        String wanted = expected(expected).get(method);
        assertNotNull(wanted, () -> "No result of " + method + " in " + expected);
        assertEquals(wanted, bean.callAsync(method, STRING).get(30, TimeUnit.SECONDS));
    }

    static Map<String, String> expected(String resource) {
        Map<String, String> results = new LinkedHashMap<>();
        for (String line : resource(resource).split("\n")) {
            int space = line.indexOf(' ');
            if (space > 0) {
                results.put(line.substring(0, space), line.substring(space + 1));
            }
        }
        return results;
    }

    static String resource(String name) {
        try (InputStream stream = AbstractJsApiTest.class.getResourceAsStream(name)) {
            assertNotNull(stream, name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
