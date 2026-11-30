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
import io.micronaut.context.env.PropertySource
import io.micronaut.context.exceptions.CircularDependencyException
import io.micronaut.inject.BeanDefinition
import io.micronaut.typescript.annotation.processing.test.fixture.RateStore
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

import java.util.concurrent.TimeUnit

/**
 * The fields of a TypeScript bean that Micronaut injects: the Java type of the class has a field for each, which
 * Micronaut sets, and the JavaScript object of each event loop is assigned what they hold.
 */
class FieldInjectionSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Inject, Named, Singleton } from "java:jakarta.inject";
import { Property, Value } from "java:io.micronaut.context.annotation";
import type { BeanContext } from "java:io.micronaut.context";
import type { int } from "micronaut";

export interface Salute {
    salute(name: string): string;
}

@Singleton
@Named("plain")
export class Plain implements Salute {
    salute(name: string): string {
        return `Hi ${name}`;
    }
}

@Singleton
@Named("formal")
export class Formal implements Salute {
    salute(name: string): string {
        return `Good day, ${name}`;
    }
}

@Singleton
export class Counter {
    private count = 0;

    next(): int {
        return ++this.count;
    }
}

@Singleton
export class Desk {
    @Inject
    private counter!: Counter;

    @Inject
    private readonly context!: BeanContext;

    @Inject
    @Named("formal")
    protected formal!: Salute;

    @Named("plain")
    plain!: Salute;

    @Value("${desk.sign:Reception}")
    private sign!: string;

    @Property({ name: "desk.limit" })
    private limit!: int;

    @Property({ name: "desk.note" })
    private note: string | null = "not set by anyone";

    private visits = 10;
    private readonly atConstruction: string;

    constructor() {
        this.atConstruction = typeof this.counter;
    }

    greet(name: string): string {
        return `${this.sign}: ${this.formal.salute(name)} / ${this.plain.salute(name)}`;
    }

    ticket(): int {
        return this.counter.next();
    }

    visit(): int {
        return ++this.visits;
    }

    describe(): string {
        return `limit ${this.limit}, note ${this.note}, running ${this.context.isRunning()}, in the constructor ${this.atConstruction}`;
    }
}
'''

    void "Micronaut injects the fields of a TypeScript bean as it injects those of a Java class"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["desk.limit": 7])
        def desk = getBean(context, "app.Desk")
        def counter = getBean(context, "app.Counter")
        def loop = eventLoops(context).loops().get(1)

        expect: "a bean with a qualifier, one that only a qualifier marks, and a value of the configuration with a default"
        desk.greet("Fred") == "Reception: Good day, Fred / Hi Fred"

        and: "a property, a property that is absent where the field may be null, a Java bean, and nothing yet in the constructor"
        desk.describe() == "limit 7, note null, running true, in the constructor undefined"

        and: "on a loop the field holds the object of that loop, which the two classes share"
        loop.submit { [counter.next(), desk.ticket(), counter.next()] }.get(5, TimeUnit.SECONDS) == [1, 2, 3]

        and: "a field nothing injects keeps what the class gave it"
        loop.submit { desk.visit() }.get(5, TimeUnit.SECONDS) == 11

        cleanup:
        context.close()
    }

    void "what Micronaut injects again reaches the objects the event loops already have"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["desk.limit": 7])
        def desk = getBean(context, "app.Desk")
        def loops = eventLoops(context).loops()

        expect: "every loop has its object"
        loops.collect { loop -> loop.submit { desk.greet("Fred") }.get(5, TimeUnit.SECONDS) }.unique() == ["Reception: Good day, Fred / Hi Fred"]

        when: "the configuration changes, and Micronaut injects the bean again"
        context.environment.addPropertySource(PropertySource.of("later", ["desk.sign": "Closed", "desk.limit": 9]))
        context.environment.refresh()
        context.inject(desk)

        then: "the objects are the same ones, and hold what the fields hold now"
        loops.collect { loop -> loop.submit { [desk.greet("Fred"), desk.describe(), desk.visit()] }.get(5, TimeUnit.SECONDS) }.unique() ==
            [["Closed: Good day, Fred / Hi Fred", "limit 9, note null, running true, in the constructor undefined", 11]]

        when: "a bean is refreshed, as one is that depends on what was built again"
        context.environment.addPropertySource(PropertySource.of("latest", ["desk.sign": "Open again"]))
        context.environment.refresh()
        context.refreshBean(context.findBeanRegistration(desk).get())

        then:
        loops.collect { loop -> loop.submit { desk.greet("Fred") }.get(5, TimeUnit.SECONDS) }.unique() == ["Open again: Good day, Fred / Hi Fred"]

        cleanup:
        context.close()
    }

    void "the bean definition has an injection point for each injected field and the Java type a public field"() {
        given:
        BeanDefinition definition = buildBeanDefinition("app", "Desk", SOURCE)
        String stub = buildStubSources("app", SOURCE)["app.Desk"]

        expect:
        definition.injectedFields*.name == ["counter", "context", "formal", "plain", "sign", "limit", "note"]
        definition.injectedFields.find { it.name == "formal" }.annotationMetadata.stringValue("jakarta.inject.Named").get() == "formal"
        definition.injectedFields.find { it.name == "note" }.asArgument().isNullable()

        and:
        stub.contains("public Counter counter;")
        stub.contains("public BeanContext context;")
        stub.contains("public Salute formal;")
        stub.contains("implements JsBeanHolder, JsInjectedFields")
        stub.contains('.injected(this)')
        // mapOfType hands out the beans as the values of a map, for which TypeScript is given the objects of its loop
        stub.contains('return new Object[]{"counter",this.counter,"context",JsBlockingMethods.of(this.context).returning("getBean").returning("findBean").returning("getBeansOfType").returning("mapOfType").returning("getProxyTargetBean").returning("findOrInstantiateBean").returning("getAttribute").returning("removeAttribute").returning("createBean").returning("destroyBean").build(),"formal",this.formal,"plain",this.plain,"sign",this.sign,"limit",this.limit,"note",this.note};')

        and: "nothing else of the class is a field of the Java type"
        !stub.contains("visits")
        !stub.contains("atConstruction")
    }

    void "a field of a constructor parameter, a static field and a field without an injecting annotation are left alone"() {
        given:
        String source = '''\
import { Named, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import { Nullable } from "java:io.micronaut.core.annotation";

@Singleton
export class Sign {
    @Nullable
    private label: string | null = "kept";

    static shared = "static";

    constructor(@Value("${sign.text:Open}") private readonly text: string) {
    }

    read(): string {
        return `${this.text}, ${this.label}, ${Sign.shared}`;
    }
}
'''
        ApplicationContext context = buildContext(source)

        expect:
        getBean(context, "app.Sign").read() == "Open, kept, static"
        context.getBeanDefinition(context.classLoader.loadClass("app.Sign")).injectedFields.isEmpty()
        !buildStubSources("app", source)["app.Sign"].contains("JsInjectedFields")

        cleanup:
        context.close()
    }

    void "a class is injected with the fields of the classes it extends, also of another directory"() {
        given:
        Map<String, String> sources = [
            "base/support.ts": '''\
import { Inject, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";

@Singleton
export class Clock {
    now(): string {
        return "noon";
    }
}

export abstract class Timed {
    @Inject
    protected clock!: Clock;

    @Value("${timed.zone:UTC}")
    protected zone!: string;

    time(): string {
        return `${this.clock.now()} ${this.zone}`;
    }
}
''',
            "app/source.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import { Timed } from "../base/support";

@Singleton
export class Report extends Timed {
    @Value("${report.title:Daily}")
    private title!: string;

    @Value("${report.zone:CET}")
    protected zone: string = "";

    head(): string {
        return `${this.title} at ${this.time()}`;
    }
}
''']
        ApplicationContext context = buildContext(sources, [:], [:])

        expect: "a field the class declares again, which TypeScript allows with an initializer, holds what the class asks for"
        getBean(context, "app.Report").head() == "Daily at noon CET"

        cleanup:
        context.close()
    }

    void "two classes that need each other are refused as in Java, unless one asks for a provider"() {
        given:
        String source = '''\
import { Inject, Singleton } from "java:jakarta.inject";
import type { Provider } from "java:jakarta.inject";

@Singleton
export class Ping {
    @Inject
    private pong!: Pong;

    name(): string {
        return "ping";
    }
}

@Singleton
export class Pong {
    @Inject
    private ping!: Ping;

    name(): string {
        return "pong";
    }
}

@Singleton
export class Left {
    @Inject
    private right!: Provider<Right>;

    name(): string {
        return "left";
    }

    other(): string {
        return this.right.get().name();
    }
}

@Singleton
export class Right {
    @Inject
    private left!: Left;

    name(): string {
        return "right";
    }

    other(): string {
        return this.left.name();
    }
}
'''
        ApplicationContext context = buildContext(source)

        expect:
        getBean(context, "app.Left").other() == "right"
        getBean(context, "app.Right").other() == "left"

        when:
        getBean(context, "app.Ping")

        then:
        def e = thrown(CircularDependencyException)
        e.message.contains("Failed to inject value for field [pong] of class: app.Ping")

        cleanup:
        context.close()
    }

    void "a method that runs after injection finds the fields, and a method that is injected is called"() {
        given:
        String source = '''\
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Paper {
    size(): string {
        return "A4";
    }
}

@Singleton
export class Printer {
    @Value("${printer.name:Office}")
    private name!: string;

    private ready = "not ready";
    private paper = "none";

    @Inject
    private recorder!: Recorder;

    @Inject
    load(paper: Paper): void {
        this.paper = paper.size();
    }

    @PostConstruct
    start(): void {
        this.ready = `${this.name} is ready`;
        this.recorder.record("started");
    }

    @PreDestroy
    stop(): void {
        this.recorder.record("stopped");
    }

    status(): string {
        return `${this.ready}, paper ${this.paper}`;
    }
}
'''
        ApplicationContext context = buildContext(source)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        def printer = getBean(context, "app.Printer")

        expect: "each loop made the calls on its object, as it created it"
        eventLoops(context).loops().collect { loop -> loop.submit { printer.status() }.get(5, TimeUnit.SECONDS) } == ["Office is ready, paper A4"] * 2
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["started", "started"]
        recorder.recorded().collect { it.replaceAll(/.* on /, "") }.toSet().size() == 2

        when:
        context.close()

        then:
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["started", "started", "stopped", "stopped"]
    }

    void "a blocking method of a Java bean in a field is awaited and runs off the event loop"() {
        given:
        String source = '''\
import { Inject, Singleton } from "java:jakarta.inject";
import type { RateStore } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Prices {
    @Inject
    private readonly store!: RateStore;

    async price(sku: string, count: int): Promise<number> {
        const rate = await this.store.findRate(sku);
        await this.store.record(sku, count);
        return rate * count;
    }

    storeName(): string {
        return this.store.name();
    }
}
'''
        ApplicationContext context = buildContext(source)
        RateStore store = new RateStore()
        context.registerSingleton(RateStore, store)
        def prices = getBean(context, "app.Prices")

        expect:
        prices.price("abcd", 3).toCompletableFuture().get(5, TimeUnit.SECONDS) == 18.0d
        store.threads() == ["virtual", "virtual"]
        prices.storeName() == "rates"

        and: "the view is of the field Micronaut set"
        buildStubSources("app", source)["app.Prices"].contains('return ((RateStore) target).findRate((String) arguments.get(0));')

        cleanup:
        context.close()
    }
}
