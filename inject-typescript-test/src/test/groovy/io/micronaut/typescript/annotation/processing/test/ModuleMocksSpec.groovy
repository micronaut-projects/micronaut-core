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

/**
 * A test file that replaces modules with {@code vi.mock} imports what it imports after those calls: the build writes
 * its imports as ones that wait, so that what the file imports is given what stands in for a module.
 */
class ModuleMocksSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String RATES = '''\
export function rateOf(currency: string): number {
    return currency === "EUR" ? 0.9 : 1;
}
'''

    private static final String QUOTES = '''\
import { rateOf } from "./rates";

export interface Quote {
    text: string;
}

export function quote(amount: number, currency: string): Quote {
    return { text: `${amount * rateOf(currency)} ${currency}` };
}
'''

    // what a test file imports for what it does as it is loaded, and one it imports after the calls
    private static final String SETUP = '''\
export const ready = true;
'''

    // the object of Vitest is declared here: the build reads the calls, and nothing of the package
    private static final String MOCKING = '''\
import type { Quote } from "./quotes";
import * as rates from "./rates";
import {
    quote as quoted,
    type Quote as Quoted
} from "./quotes";
import "./setup";

declare const vi: { mock(path: string, factory?: () => unknown): void; unmock(path: string): void };

vi.mock("./rates", () => ({
    rateOf: () => 2
}));
// a comment before a call is no part of it
vi.unmock("./setup")
import { ready } from "./setup";

export function probe(): Quote | Quoted | boolean {
    return ready && rates.rateOf("EUR") > 0 ? quoted(1, "EUR") : false;
}
'''

    private static final String PLAIN = '''\
import { quote } from "./quotes";

export function plain(): string {
    return quote(1, "EUR").text;
}
'''

    void "the imports of a test file that calls vi.mock wait until after the calls"() {
        given:
        ApplicationContext context = buildContext(["shop/rates.ts": RATES, "shop/quotes.ts": QUOTES, "shop/setup.ts": SETUP,
                                                   "shop/mocking.test.ts": MOCKING, "shop/plain.test.ts": PLAIN])
        Closure<String> emitted = { String module -> context.classLoader.getResources("META-INF/micronaut/typescript/modules/" + module).nextElement().text }

        when:
        String mocking = emitted("shop/mocking.test.js")
        List<String> lines = mocking.readLines()

        then: "no import of the file is one the engine does before the first statement"
        !lines.any { it.startsWith("import ") }

        and: "after the last of the calls the modules that were mocked are put in place, and what stood before the calls is imported, in its order"
        int last = lines.findIndexOf { it.startsWith('vi.unmock("./setup")') }
        int function = lines.findIndexOf { it.startsWith("export function probe") }
        lines.subList(last, function).collect { it.strip() }.findAll { !it.isEmpty() } == [
            'vi.unmock("./setup");',
            'await globalThis.__vitest_mocker__?.resolveMocks();',
            'const __micronautM0 = await import("./rates");',
            'const rates = __micronautM0;',
            'const __micronautM1 = await import("./quotes");',
            'const { quote: quoted } = __micronautM1;',
            'await import("./setup");',
            // an import after the calls waits where it stands
            'const __micronautM3 = await import("./setup");',
            'const { ready } = __micronautM3;'
        ]

        and: "the calls come before all of it, and an import of types alone is none the compiler emits"
        lines.findIndexOf { it.startsWith('vi.mock("./rates"') } < last
        !mocking.contains("Quoted")

        and: "a test file that mocks nothing imports as it is written"
        emitted("shop/plain.test.js").readLines().first() == 'import { quote } from "./quotes";'

        cleanup:
        context.close()
    }
}
