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

import java.util.concurrent.TimeUnit

/**
 * The static methods of a TypeScript class, called from Java: on the class each event loop has, as a method of a
 * bean is called on the object each loop has.
 */
class StaticMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";
import { EveryLoop } from "java:io.micronaut.context.typescript";
import type { int } from "micronaut";

@Singleton
export class Tickets {
    private static issued = 0;

    static issue(): int {
        return ++Tickets.issued;
    }

    static count(): int {
        return Tickets.issued;
    }

    static label(prefix: string, number: int): string {
        return `${prefix}-${number}`;
    }

    static async later(name: string): Promise<string> {
        await Promise.resolve();
        return `later ${name}`;
    }

    static refuse(): void {
        throw new RangeError("sold out");
    }

    @EveryLoop
    static reset(): void {
        Tickets.issued = 0;
    }

    take(): int {
        return Tickets.issue();
    }

    resetAll(): void {
        Tickets.reset();
    }
}
'''

    void "a static method of a TypeScript class is called from Java"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        Class<?> tickets = context.classLoader.loadClass("app.Tickets")
        def bean = getBean(context, "app.Tickets")
        def loops = eventLoops(context).loops()

        expect: "arguments go in and what is returned comes back, also what arrives later"
        tickets.label("A", 3) == "A-3"
        tickets.later("Sam").toCompletableFuture().get(5, TimeUnit.SECONDS) == "later Sam"

        and: "a thread that is no event loop is carried to the loops in turn, and each loop has its own class"
        (1..4).collect { tickets.issue() }.sort() == [1, 1, 2, 2]

        and: "on a loop it is the class the objects of that loop see"
        loops.get(1).submit { [tickets.issue(), bean.take(), tickets.issue()] }.get(5, TimeUnit.SECONDS) == [3, 4, 5]

        when: "a static method is marked for every loop"
        tickets.reset()

        then:
        loops.collect { loop -> loop.submit { tickets.issue() }.get(5, TimeUnit.SECONDS) } == [1, 1]

        when: "TypeScript calls it on one loop (BL21)"
        loops.collect { loop -> loop.submit { tickets.issue() }.get(5, TimeUnit.SECONDS) }
        loops.get(0).submit { bean.resetAll() }.get(5, TimeUnit.SECONDS)

        then: "every loop runs it, the one of the call at once"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert loops.collect { loop -> loop.submit { tickets.count() }.get(5, TimeUnit.SECONDS) } == [0, 0]
        }

        when:
        tickets.refuse()

        then:
        def e = thrown(RuntimeException)
        e.message.contains("sold out")

        when:
        String stub = buildStubSources("app", SOURCE)["app.Tickets"]

        then:
        stub.contains('public static int issue() {')
        stub.contains('return JsRuntime.statics("/app/source.js", "Tickets").call("issue", int.class, new Object[]{});')
        stub.contains('JsRuntime.statics("/app/source.js", "Tickets").callOnEveryLoop("reset", new Object[]{});')

        cleanup:
        context.close()
    }

    void "a static method finds the application by the event loop it is called on, or the only one that runs"() {
        given:
        ApplicationContext first = buildContext(SOURCE)
        Class<?> tickets = first.classLoader.loadClass("app.Tickets")

        expect:
        tickets.label("B", 1) == "B-1"

        when: "a second application runs the same class"
        ApplicationContext second = buildContext(SOURCE)
        Class<?> others = second.classLoader.loadClass("app.Tickets")
        tickets.label("B", 2)

        then: "a thread that is no event loop cannot say which is meant"
        def ambiguous = thrown(IllegalStateException)
        ambiguous.message.contains("2 applications in this JVM run TypeScript")

        and: "an event loop of either can"
        eventLoops(first).loops().get(0).submit { tickets.issue() }.get(5, TimeUnit.SECONDS) == 1
        eventLoops(second).loops().get(0).submit { [others.issue(), others.issue()] }.get(5, TimeUnit.SECONDS) == [1, 2]

        when:
        second.close()

        then: "and with one left it is that one again"
        tickets.label("B", 3) == "B-3"

        when:
        first.close()
        tickets.label("B", 4)

        then:
        def none = thrown(IllegalStateException)
        none.message.contains("no application that has beans written in TypeScript is running")
    }

    void "a static method returns the object of a bean, and a data class has static methods (BL62)"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected()
export class Point {
    constructor(readonly x: number, readonly y: number) {
    }

    static origin(): Point {
        return new Point(0, 0);
    }

    static distance(a: Point, b: Point): number {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }
}

@Singleton
export class Registry {
    private static last: Registry | null = null;

    constructor() {
        Registry.last = this;
    }

    static current(): Registry | null {
        return Registry.last;
    }

    name(): string {
        return "registry";
    }
}
''')
        Class<?> points = context.classLoader.loadClass("app.Point")
        Class<?> registries = context.classLoader.loadClass("app.Registry")
        def bean = getBean(context, "app.Registry")
        bean.name()

        expect: "a static method of a data class takes and returns copies of its data"
        points.origin().x == 0d
        points.distance(points.origin(), points.getConstructor(double, double).newInstance(3d, 4d)) == 5d

        and: "a static method that returns the object of a bean returns the bean"
        registries.current().is(bean)

        cleanup:
        context?.close()
    }
}
