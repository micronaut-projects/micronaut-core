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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The loggers of an application: the console of a module, whose logger is named after the module, and the
 * {@code Logger} of the module {@code micronaut}, whose lines have fields.
 */
class JsLoggingTest extends AbstractJsApiTest {

    // what the build has a module import, for the logger of a name
    private static final String CONSOLE_OF = "import console from \"micronaut-console:%s\";\n";

    private final List<Logger> touched = new ArrayList<>();
    private Logger root;
    private ListAppender<ILoggingEvent> logged;

    @BeforeEach
    void listen() {
        root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        logged = new ListAppender<>();
        logged.start();
        root.addAppender(logged);
    }

    @AfterEach
    void detach() {
        root.detachAppender(logged);
        touched.forEach(logger -> logger.setLevel(null));
    }

    private void level(String name, Level level) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        logger.setLevel(level);
        touched.add(logger);
    }

    // the lines of the loggers of the test: those of the framework are left out
    private List<String> events() {
        List<String> events = new ArrayList<>();
        for (ILoggingEvent event : logged.list) {
            if (!event.getLoggerName().startsWith("io.")) {
                events.add(event.getLoggerName() + " " + event.getLevel() + " " + event.getFormattedMessage());
            }
        }
        return events;
    }

    private ILoggingEvent event(String message) {
        for (ILoggingEvent event : logged.list) {
            if (event.getFormattedMessage().equals(message)) {
                return event;
            }
        }
        throw new AssertionError("No line " + message + " in " + events());
    }

    private static Map<String, Object> fields(ILoggingEvent event) {
        Map<String, Object> fields = new LinkedHashMap<>();
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs != null) {
            pairs.forEach(pair -> fields.put(pair.key, pair.value));
        }
        return fields;
    }

    @Test
    void theConsoleOfAModuleLogsWithTheLoggerOfTheModule() {
        level("shop", Level.DEBUG);
        level("shop.orders", Level.WARN);
        level(JsConsole.LOGGER, Level.INFO);
        modules.module("/shop/orders.js", CONSOLE_OF.formatted("shop.orders")
            + "export class Orders { run() { console.info('not at this level'); console.warn('order %d', 7); console.debug('nor this'); return 'done'; } }");
        modules.module("/shop/prices.js", CONSOLE_OF.formatted("shop.prices")
            + "export class Prices { run() { console.debug('price of', 'salt'); console.group('in'); console.log('group'); console.groupEnd(); return 'done'; } }");
        modules.module("/shop/plain.js", "export class Plain { run() { console.log('no logger of its own'); console.debug('off'); return 'done'; } }");

        assertEquals("done", new JsBean(group, "/shop/orders.js", "Orders").call("run", STRING));
        assertEquals("done", new JsBean(group, "/shop/prices.js", "Prices").call("run", STRING));
        assertEquals("done", new JsBean(group, "/shop/plain.js", "Plain").call("run", STRING));

        assertEquals(List.of(
            "shop.orders WARN order 7",
            "shop.prices DEBUG price of salt",
            "shop.prices INFO in",
            "shop.prices INFO   group",
            JsConsole.LOGGER + " INFO no logger of its own"), events());
    }

    @Test
    void aModuleCallsWhatATestPutInThePlaceOfAMethodOfTheConsole() {
        level("shop", Level.INFO);
        modules.module("/shop/orders.js", CONSOLE_OF.formatted("shop.orders")
            + "export class Orders { run() { console.error('refused', 3); return 'done'; } }");
        // as a test file does, whose console is the one of the global object
        modules.module("/shop/orders.test.js", """
            export class Test {
                spy() {
                    this.seen = [];
                    this.original = console.error;
                    console.error = (...args) => { this.seen.push(args.join(' ')); };
                    return 'spied';
                }
                seenAndRestored() {
                    console.error = this.original;
                    return JSON.stringify(this.seen);
                }
            }
            """);
        JsBean test = new JsBean(group, "/shop/orders.test.js", "Test");
        JsBean orders = new JsBean(group, "/shop/orders.js", "Orders");

        assertEquals("spied", test.call("spy", STRING));
        assertEquals("done", orders.call("run", STRING));
        assertEquals("[\"refused 3\"]", test.call("seenAndRestored", STRING));
        assertEquals(List.of(), events());

        assertEquals("done", orders.call("run", STRING));
        assertEquals(List.of("shop.orders ERROR refused 3"), events());
    }

    @Test
    void aModuleThatIsCalledBeforeItRanHasItsConsole() {
        level("shop", Level.INFO);
        // each imports the other, and the second calls a function of the first before the first has run
        modules.module("/shop/first.js", CONSOLE_OF.formatted("shop.first") + """
            import { second } from "./second.js";
            export function hello(who) { console.log("hello " + who); return "said"; }
            export class First { run() { return second; } }
            """);
        modules.module("/shop/second.js", CONSOLE_OF.formatted("shop.second") + """
            import { hello } from "./first.js";
            export const second = hello("from the second");
            console.log("the second ran");
            """);

        assertEquals("said", new JsBean(group, "/shop/first.js", "First").call("run", STRING));

        assertEquals(List.of("shop.first INFO hello from the second", "shop.second INFO the second ran"), events());
    }

    @Test
    void aLoggerLogsALineWithItsFieldsAndItsError() {
        level("shop", Level.DEBUG);
        modules.module("/shop/orders.js", """
            import { Logger } from "micronaut";
            const log = new Logger("shop.orders");
            export class Orders {
                run() {
                    log.info("Order placed", { order: 17, total: 12.5, paid: true, note: null, tenant: "ada", lines: [1, "two"], to: { city: "Ulm", zip: 89073 },
                        at: new Date(Date.UTC(2026, 10, 27)) });
                    log.error("Payment refused", { order: 17 }, new RangeError("no funds"));
                    log.warn("No fields", new Error("only an error"));
                    log.debug("plain");
                    let called = 0;
                    log.trace(() => { called++; return "not written"; });
                    log.debug(() => { called++; return "written"; });
                    const forAda = log.with({ tenant: "ada" }).with({ shop: 3 });
                    forAda.info("Of a tenant", { tenant: "bob", order: 18 });
                    return JSON.stringify([called, log.name, log.isEnabled("debug"), log.isEnabled("trace"), forAda.fields, Object.keys(log.fields)]);
                }
                unnamed() {
                    try {
                        new Logger("");
                    } catch (e) {
                        return e.constructor.name + ": " + e.message;
                    }
                    return "created";
                }
            }
            """);
        JsBean orders = new JsBean(group, "/shop/orders.js", "Orders");

        assertEquals("[1,\"shop.orders\",true,false,{\"tenant\":\"ada\",\"shop\":3},[]]", orders.call("run", STRING));
        assertEquals("TypeError: A logger is created with its name, such as new Logger(\"shop.orders\")", orders.call("unnamed", STRING));

        assertEquals(List.of(
            "shop.orders INFO Order placed",
            "shop.orders ERROR Payment refused",
            "shop.orders WARN No fields",
            "shop.orders DEBUG plain",
            "shop.orders DEBUG written",
            "shop.orders INFO Of a tenant"), events());
        Map<String, Object> placed = fields(event("Order placed"));
        assertEquals(List.of("order", "total", "paid", "note", "tenant", "lines", "to", "at"), List.copyOf(placed.keySet()));
        assertEquals(17L, placed.get("order"));
        assertEquals(12.5d, placed.get("total"));
        assertEquals(true, placed.get("paid"));
        assertNull(placed.get("note"));
        assertEquals("ada", placed.get("tenant"));
        assertEquals(List.of(1L, "two"), placed.get("lines"));
        assertEquals(Map.of("city", "Ulm", "zip", 89073L), placed.get("to"));
        assertEquals(Instant.parse("2026-11-27T00:00:00Z"), placed.get("at"));
        assertNull(event("Order placed").getThrowableProxy());

        ILoggingEvent refused = event("Payment refused");
        assertEquals(Map.of("order", 17L), fields(refused));
        assertNotNull(refused.getThrowableProxy());
        assertTrue(refused.getThrowableProxy().getMessage().contains("no funds"), refused.getThrowableProxy().getMessage());
        ILoggingEvent bare = event("No fields");
        assertEquals(Map.of(), fields(bare));
        assertTrue(bare.getThrowableProxy().getMessage().contains("only an error"), bare.getThrowableProxy().getMessage());
        assertEquals(Map.of(), fields(event("plain")));
        assertInstanceOf(String.class, event("plain").getMessage());

        assertEquals(Map.of("tenant", "bob", "shop", 3L, "order", 18L), fields(event("Of a tenant")));
    }
}
