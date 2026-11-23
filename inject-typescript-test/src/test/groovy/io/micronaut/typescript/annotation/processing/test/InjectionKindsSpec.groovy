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
 * What a TypeScript class can ask to be injected with, beside a bean by its class (BL130).
 */
class InjectionKindsSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String BEANS = '''\
import { Prototype } from "java:io.micronaut.context.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";

export abstract class Engine {
    abstract start(): string;
}

@Singleton
@Named("v6")
export class V6 extends Engine {
    start(): string {
        return "v6";
    }
}

@Singleton
@Named("v8")
export class V8 extends Engine {
    start(): string {
        return "v8";
    }
}

export abstract class Missing {
    abstract never(): string;
}

let created = 0;

@Prototype
export class Ticket {
    readonly number = ++created;

    take(): number {
        return this.number;
    }
}
'''

    void "a list, an array and a set of beans"() {
        expect:
        call('''
import type { Set as JavaSet } from "java:java.util";

@Singleton
export class Garage {
    constructor(private readonly engines: Engine[], private readonly set: JavaSet<Engine>, private readonly own: Set<Engine>) {
    }

    describe(): string {
        const names = (engines: Iterable<Engine>) => [...engines].map((engine) => engine.start()).sort().join(" ");
        return `${names(this.engines)}, ${names(this.set)}, ${names(this.own)} ${this.engines[0] instanceof Engine}`;
    }
}
''') == "v6 v8, v6 v8, v6 v8 true"
    }

    void "a map of beans by their names"() {
        expect:
        call('''
@Singleton
export class Garage {
    constructor(private readonly engines: Map<string, Engine>) {
    }

    describe(): string {
        return [...this.engines.keys()].sort().join(" ") + " " + this.engines.get("v8")?.start();
    }
}
''') == "v6 v8 v8"
    }

    void "a bean that may be absent"() {
        expect:
        call('''
import type { JavaOptional } from "micronaut";

@Singleton
export class Garage {
    @Inject
    private missing!: Missing | null;

    @Inject
    @Named("v8")
    private present!: Engine | null;

    constructor(private readonly optional: JavaOptional<Missing>, @Named("v6") private readonly found: JavaOptional<Engine>, private readonly none: Missing | null) {
    }

    describe(): string {
        return `${this.missing} ${this.present?.start()} ${this.optional.isPresent()} ${this.found.get().start()} ${this.none}`;
    }
}
''') == "null v8 false v6 null"
    }

    void "a provider gives a prototype for each get"() {
        expect:
        call('''
import { BeanProvider } from "java:io.micronaut.context";
import type { Provider } from "java:jakarta.inject";

@Singleton
export class Garage {
    constructor(private readonly tickets: BeanProvider<Ticket>, private readonly others: Provider<Ticket>) {
    }

    describe(): string {
        const first = this.tickets.get();
        const second = this.tickets.get();
        const third = this.others.get();
        return `${first !== second && second !== third} ${new Set([first.take(), second.take(), third.take()]).size} ${first instanceof Ticket}`;
    }
}
''') == "true 3 true"
    }

    void "a stream of beans"() {
        expect:
        call('''
import type { Stream } from "java:java.util.stream";

@Singleton
export class Garage {
    constructor(private readonly engines: Stream<Engine>) {
    }

    describe(): string {
        return this.engines.map((engine) => engine.start()).sorted().toList().stream().skip(0).toList().toString();
    }
}
''') == "[v6, v8]"
    }

    void "a private method is injected"() {
        expect:
        call('''
@Singleton
export class Garage {
    private engine = "none";

    @Inject
    private install(@Named("v8") engine: Engine): void {
        this.engine = engine.start();
    }

    describe(): string {
        return this.engine;
    }
}
''') == "v8"
    }

    private static String imports(String garage) {
        return (BEANS + garage).readLines().findAll { it.startsWith("import ") }.join("\n") + "\n"
    }

    private String call(String garage) {
        ApplicationContext context = buildContext(imports(garage) + BEANS.replaceAll(/(?m)^import .*\n/, "") + garage.replaceAll(/(?m)^import .*\n/, ""))
        try {
            return getBean(context, "app.Garage").describe()
        } finally {
            context.close()
        }
    }
}
