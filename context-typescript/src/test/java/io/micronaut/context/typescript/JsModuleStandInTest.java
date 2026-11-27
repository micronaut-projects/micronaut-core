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
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A module that stands in the place of another for one event loop, as a test puts it there: what that loop imports
 * from then on is given it, the module itself is imported by another path, and every other loop has the module.
 */
class JsModuleStandInTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;

    private Engine engine;
    private EventLoopGroup netty;
    private JsModuleFileSystem modules;
    private JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        modules = new JsModuleFileSystem()
            .module("/shop/rates.js", """
                import { BASE } from "./base";
                export function rateOf(currency) { return currency === "EUR" ? 0.9 : 1; }
                export { BASE };
                """)
            .module("/shop/base.js", "export const BASE = \"USD\";\n")
            .module("/shop/quotes.js", """
                import { BASE, rateOf } from "./rates";
                export class Quotes {
                    quote(amount, currency) { return amount * rateOf(currency) + " " + currency + " for " + amount + " " + BASE; }
                }
                """)
            // what a test does: it may ask for the module itself first, then puts another in its place, and imports
            .module("/shop/steps.js", """
                export class Steps {
                    async standIn(modules, first) {
                        const path = String(modules.resolve("/shop/quotes.test.js", "./rates"));
                        const actual = first ? await import(String(modules.actual(path))) : null;
                        globalThis.__standIn = { rateOf: () => 2, BASE: actual ? actual.BASE + "!" : "GBP" };
                        modules.standIn(path, "export const rateOf = globalThis.__standIn.rateOf; export const BASE = globalThis.__standIn.BASE;\\n");
                        const { Quotes } = await import("/shop/quotes.js");
                        const itself = await import(String(modules.actual(path)));
                        return path + ": " + new Quotes().quote(10, "JPY") + ", itself " + itself.rateOf("EUR") + " " + itself.BASE;
                    }
                    async plain() {
                        const { Quotes } = await import("/shop/quotes.js");
                        return new Quotes().quote(10, "EUR");
                    }
                }
                """);
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(java.util.List.of()), null);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    private ProxyObject standIns() {
        Map<String, Object> functions = new HashMap<>();
        functions.put("resolve", (ProxyExecutable) arguments -> modules.resolve(arguments[0].asString(), arguments[1].asString()));
        functions.put("actual", (ProxyExecutable) arguments -> modules.actual(arguments[0].asString()));
        functions.put("standIn", (ProxyExecutable) arguments -> {
            modules.standIn(arguments[0].asString(), arguments[1].asString());
            return null;
        });
        return ProxyObject.fromMap(functions);
    }

    @Test
    void whatALoopImportsAfterwardsIsGivenWhatStandsIn() throws Exception {
        JsBean steps = new JsBean(group, "/shop/steps.js", "Steps");
        assertEquals("/shop/rates.js: 20 JPY for 10 GBP, itself 0.9 USD", steps.callAsync("standIn", STRING, standIns(), false).get(30, TimeUnit.SECONDS));
    }

    @Test
    void alsoWhereTheModuleItselfWasImportedFirst() throws Exception {
        JsBean steps = new JsBean(group, "/shop/steps.js", "Steps");
        assertEquals("/shop/rates.js: 20 JPY for 10 USD!, itself 0.9 USD", steps.callAsync("standIn", STRING, standIns(), true).get(30, TimeUnit.SECONDS));
    }
}
