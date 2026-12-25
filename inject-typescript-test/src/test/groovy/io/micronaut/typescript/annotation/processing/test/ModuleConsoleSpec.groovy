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

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.context.ApplicationContext
import org.slf4j.LoggerFactory

/**
 * The console of a module logs with a logger named after the module, so that a level is set for a part of an
 * application: the build has a module that names {@code console} import the console of its logger. And the
 * {@code Logger} of the module {@code micronaut}, whose lines have fields.
 */
class ModuleConsoleSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String ORDERS = '''\
import { Singleton } from "java:jakarta.inject";
import { Logger } from "micronaut";
import { priceOf } from "./prices";

const log = new Logger("shop.orders.audit");

@Singleton
export class Orders {
    place(sku: string): string {
        console.debug("placing %s", sku);
        const price = priceOf(sku);
        console.log("placed", sku);
        log.info("Order placed", { sku, price });
        return sku + ":" + price;
    }
}
'''

    // the two modules import each other, and this one logs as it runs
    private static final String PRICES = '''\
import { Orders } from "./orders";

console.info("the prices are read");

export function priceOf(sku: string): number {
    console.warn("no price list of", typeof Orders, "so", sku, "costs", 3);
    return 3;
}
'''

    // a module that has a console of its own keeps it, and a test file keeps the console of the global object
    private static final String OWN = '''\
import { Singleton } from "java:jakarta.inject";

const seen: string[] = [];
const console = { log: (...args: unknown[]): void => { seen.push(args.join(" ")); } };

@Singleton
export class Own {
    run(): string {
        console.log("kept", "here");
        return seen.join();
    }
}
'''

    private static final String TEST_FILE = '''\
import type { Orders } from "./orders";

export function spying(orders: Orders): string {
    const seen: string[] = [];
    const original = console.log;
    console.log = (...args: unknown[]): void => { seen.push(args.join(" ")); };
    try {
        orders.place("salt");
    } finally {
        console.log = original;
    }
    console.log("the test file logs");
    return seen.join();
}
'''

    // what calls the function of the test file, which declares no bean
    private static final String RUNNER = '''\
import { Singleton } from "java:jakarta.inject";
import { Orders } from "./orders";
import { spying } from "./orders.test";

@Singleton
export class Runner {
    constructor(private readonly orders: Orders) {
    }

    run(): string {
        return spying(this.orders);
    }
}
'''

    private static final Map<String, String> SOURCES = ["shop/orders.ts": ORDERS, "shop/prices.ts": PRICES, "shop/own.ts": OWN, "shop/orders.test.ts": TEST_FILE,
                                                        "shop/runner.ts": RUNNER]

    private Logger root
    private ListAppender<ILoggingEvent> logged
    private List<Logger> touched = []

    def setup() {
        root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
        logged = new ListAppender<>()
        logged.start()
        root.addAppender(logged)
    }

    def cleanup() {
        root.detachAppender(logged)
        touched.each { it.setLevel(null) }
    }

    private void level(String name, Level level) {
        Logger logger = (Logger) LoggerFactory.getLogger(name)
        logger.setLevel(level)
        touched << logger
    }

    // the lines of the application: those of the framework are left out
    private List<String> lines() {
        return logged.list.findAll { !it.loggerName.startsWith("io.") }.collect { "${it.loggerName} ${it.level} ${it.formattedMessage}".toString() }
    }

    void "the console of a module logs with the logger of the module"() {
        given:
        level("shop", Level.DEBUG)
        level("shop.prices", Level.WARN)
        level("micronaut.typescript.console", Level.INFO)
        ApplicationContext context = buildContext(SOURCES)

        when: "a module logs, and calls one that logs"
        String placed = getBean(context, "shop.Orders").place("salt")

        then: "each line has the logger of its module, at the level set for it or for the directory it is in"
        placed == "salt:3"
        lines() == [
            "shop.orders DEBUG placing salt",
            "shop.prices WARN no price list of function so salt costs 3",
            "shop.orders INFO placed salt",
            "shop.orders.audit INFO Order placed"]
        logged.list.find { it.loggerName == "shop.orders.audit" }.keyValuePairs.collectEntries { [it.key, it.value] } == [sku: "salt", price: 3L]

        when: "a module declares a console of its own"
        logged.list.clear()
        String own = getBean(context, "shop.Own").run()

        then: "it is the one the module calls"
        own == "kept here"
        lines() == []

        when: "a test file puts a function in the place of a method of the console, and calls the application"
        String seen = getBean(context, "shop.Runner").run()

        then: "the function was called by the module of the application, and the test file logs with the console of the global object"
        seen == "placed salt"
        lines() == [
            "shop.orders DEBUG placing salt",
            "shop.prices WARN no price list of function so salt costs 3",
            "shop.orders.audit INFO Order placed",
            "micronaut.typescript.console INFO the test file logs"]

        cleanup:
        context.close()
    }

    void "the import of the console is on the first line of the emitted module, and only where the console is named"() {
        given:
        ApplicationContext context = buildContext(SOURCES)
        Closure<String> emitted = { String module -> context.classLoader.getResources("META-INF/micronaut/typescript/modules/shop/" + module).nextElement().text }

        expect:
        emitted("orders.js").startsWith('import console from "micronaut-console:shop.orders";')
        emitted("prices.js").startsWith('import console from "micronaut-console:shop.prices";')
        !emitted("own.js").contains("micronaut-console:")
        !emitted("orders.test.js").contains("micronaut-console:")
        !emitted("runner.js").contains("micronaut-console:")

        cleanup:
        context.close()
    }
}
