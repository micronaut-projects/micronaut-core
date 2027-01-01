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
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * The methods Micronaut calls while it creates a bean. A bean written in TypeScript has an object on every event
 * loop, so each of them runs the methods, and the bean is created when they have.
 */
class LifecycleSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Warm {
    @Inject
    private recorder!: Recorder;

    private state = "cold";

    @PostConstruct
    async warmUp(): Promise<void> {
        await Promise.resolve();
        await new Promise<void>(resolve => setTimeout(resolve, 20));
        this.state = "warm";
        this.recorder.record("warmed");
    }

    status(): string {
        return this.state;
    }

    reset(): void {
        this.state = "cold";
    }
}

@Singleton
export class Broken {
    @Value("${broken.how:throws}")
    private how!: string;

    @PostConstruct
    start(): void {
        if (this.how === "throws") {
            throw new RangeError("cannot start");
        }
    }
}

let attempts = 0;

@Singleton
export class Flaky {
    @PostConstruct
    start(): void {
        if (++attempts === 1) {
            throw new RangeError("cannot start yet");
        }
    }

    attempts(): number {
        return attempts;
    }
}

@Singleton
export class BrokenLater {
    @PostConstruct
    async start(): Promise<void> {
        await Promise.resolve();
        throw new RangeError("cannot start later");
    }
}
'''

    private static final String ONE_OBJECT_EACH = '''\
import { DependsOn } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
@OneObject
export class Publisher {
    constructor(private readonly recorder: Recorder) {
        recorder.record("publisher created");
    }

    @PreDestroy
    close(): void {
        this.recorder.record("publisher closed");
    }
}

@Singleton
@OneObject
@DependsOn(Publisher)
export class Consumer {
    constructor(private readonly recorder: Recorder) {
        recorder.record("consumer created");
    }

    name(): string {
        return "consumer";
    }

    @PreDestroy
    stop(): void {
        this.recorder.record("consumer stopped");
    }
}
'''

    void "a bean is created when the method that runs after injection has finished on every event loop, also an async one"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        def warm = getBean(context, "app.Warm")

        then: "nothing is waited for afterwards: every loop has its object, and each has awaited what the method awaits"
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["warmed", "warmed"]
        eventLoops(context).loops().collect { loop -> loop.submit { warm.status() }.get(5, TimeUnit.SECONDS) } == ["warm", "warm"]

        cleanup:
        context.close()
    }

    void "a method that fails after injection fails the bean"() {
        given:
        ApplicationContext context = buildContext(SOURCE)

        when:
        getBean(context, "app.Broken")

        then:
        def failed = thrown(BeanInstantiationException)
        failed.message.contains("cannot start")

        when: "the promise of an async one is rejected"
        getBean(context, "app.BrokenLater")

        then:
        def later = thrown(BeanInstantiationException)
        later.message.contains("cannot start later")

        cleanup:
        context.close()
    }

    void "an event loop that creates a bean runs the method on its own object and does not wait for the others"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        def loops = eventLoops(context).loops()

        when: "the first call for the bean arrives on a loop"
        def warm = loops.get(0).submit { getBean(context, "app.Warm") }.get(5, TimeUnit.SECONDS)

        then: "the bean is there, and every loop finishes what the method awaits"
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().size() == 2
            assert loops.collect { loop -> loop.submit { warm.status() }.get(5, TimeUnit.SECONDS) } == ["warm", "warm"]
        }

        cleanup:
        context.close()
    }

    void "a method that fails after injection fails the call of an event loop that created the bean, and the next one tries again"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        def loop = eventLoops(context).loops().get(0)

        when: "the bean is called by the task that asked for it"
        loop.submit { getBean(context, "app.Flaky").attempts() }.get(5, TimeUnit.SECONDS)

        then:
        def failed = thrown(ExecutionException)
        failed.cause.message.contains("cannot start yet")

        expect: "the object was not created again in between"
        loop.submit { getBean(context, "app.Flaky").attempts() }.get(5, TimeUnit.SECONDS) == 2

        cleanup:
        context.close()
    }

    void "an event loop creates the objects of the beans it asked for in the order of the beans"() {
        given:
        ApplicationContext context = buildContext(ONE_OBJECT_EACH)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        def home = eventLoops(context).first()

        when:
        home.submit { getBean(context, "app.Consumer").name() }.get(5, TimeUnit.SECONDS)

        then: "also where the second is called at once"
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["publisher created", "consumer created"]

        cleanup:
        context.close()
    }

    void "an object no application context created is refused, whatever the method returns"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        def made = context.classLoader.loadClass("app.Warm").getConstructor().newInstance()

        when:
        made.reset()

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("has no event loops")

        cleanup:
        context.close()
    }

    void "a bean of one object is constructed as Micronaut creates it, in the order DependsOn asks for, and destroyed in the reverse order"() {
        given:
        ApplicationContext context = buildContext(ONE_OBJECT_EACH)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        getBean(context, "app.Consumer")

        then: "no method of the beans was called, and their constructors ran"
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["publisher created", "consumer created"]

        when:
        context.stop()

        then:
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["publisher created", "consumer created", "consumer stopped", "publisher closed"]

        cleanup:
        if (context.isRunning()) {
            context.close()
        }
    }

    void "a decorator of a Java annotation may name a class whose module imports the decorated one"() {
        given: "modules that import each other, which the JavaScript of the decorator would not load"
        ApplicationContext context = buildContext([
            "app/strategy.ts": '''\
import { DefaultImplementation } from "java:io.micronaut.context.annotation";
import { DefaultStrategy } from "./defaultStrategy";

@DefaultImplementation(DefaultStrategy)
export abstract class Strategy {
    abstract name(): string;
}
''',
            "app/defaultStrategy.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Strategy } from "./strategy";

@Singleton
export class DefaultStrategy extends Strategy {
    name(): string {
        return "default";
    }
}
'''], [:], [:])

        expect:
        getBean(context, "app.Strategy").name() == "default"

        cleanup:
        context.close()
    }

    void "a decorator of a Java annotation names an interface as Java names a class, and a class before its declaration"() {
        given:
        ApplicationContext context = buildContext([
            "app/engine.ts": '''\
export interface Engine {
    start(): string;
}
''',
            "app/engines.ts": '''\
import { Replaces, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Engine } from "./engine";

@Singleton
export class V8Engine implements Engine {
    start(): string {
        return "V8";
    }
}

@Singleton
@Replaces(Engine)
@Requires({ beans: Garage })
export class ElectricEngine implements Engine {
    start(): string {
        return "Electric";
    }
}

@Singleton
export class Garage {
    constructor(private readonly engines: Engine[]) {
    }

    starts(): string[] {
        return this.engines.map(engine => engine.start());
    }
}
'''], [:], [:])

        expect: "the interface is the Java interface, and the class is the one declared after the decorator"
        getBean(context, "app.Garage").starts() == ["Electric"]

        cleanup:
        context.close()
    }

    void "a documentation comment with an @ of its own above a decorator of a Java annotation stays a comment"() {
        given:
        ApplicationContext context = buildContext([
            "app/writer.ts": '''\
import { Singleton } from "java:jakarta.inject";

/**
 * Writes what a {@link Writer} is given, as {@code text}.
 * // a comment line inside it, @Singleton
 */
// a line comment with an @ too
@Singleton
export class Writer {
    write(text: string): string {
        return "wrote " + text;
    }
}
'''], [:], [:])

        expect: "the decorator is left out, and the comment above it with it intact"
        getBean(context, "app.Writer").write("it") == "wrote it"

        cleanup:
        context.close()
    }

    void "an interface is still no value outside the decorators of Java annotations"() {
        when:
        buildBeanDefinition("app", "Garage", '''\
import { Singleton } from "java:jakarta.inject";

export interface Engine {
    start(): string;
}

@Singleton
export class Garage {
    engineType(): unknown {
        return Engine;
    }
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("TS2693")
    }

    void "a listener for a bean that is initialized configures it, and is told why it cannot call a method that returns a value yet"() {
        given:
        ApplicationContext context = buildContext('''\
import { BeanInitializedEventListener, BeanInitializingEvent } from "java:io.micronaut.context.event";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { PostConstruct } from "java:jakarta.annotation";

@Singleton
export class Counter {
    private count = 1;

    @PostConstruct
    ready(): void {
    }

    bump(): void {
        this.count++;
    }

    current(): number {
        return this.count;
    }
}

@Singleton
export class Watcher implements BeanInitializedEventListener<Counter> {
    @Inject
    private recorder!: Recorder;

    onInitialized(event: BeanInitializingEvent<Counter>): Counter {
        const counter = event.getBean();
        counter.bump();
        try {
            counter.current();
        } catch (e) {
            this.recorder.record(String((e as Error).message));
        }
        return counter;
    }
}
''')

        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        def counter = getBean(context, "app.Counter")

        then: "what returns nothing is made on every object once there are objects, and what returns a value is refused with the reason"
        counter.current() == 2
        recorder.recorded().size() == 1
        recorder.recorded()[0].contains("is still being created and has no objects yet")

        cleanup:
        context?.close()
    }
}
