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
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.exceptions.BeanCreationException
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.core.annotation.Order
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

/**
 * The order TypeScript beans are destroyed in, and what is destroyed when a bean could not be created.
 */
class DestructionOrderSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { BeanProvider } from "java:io.micronaut.context";
import { Bean, DependsOn, Factory, Prototype, Value } from "java:io.micronaut.context.annotation";
import { ShutdownEvent } from "java:io.micronaut.context.event";
import { DisabledBeanException } from "java:io.micronaut.context.exceptions";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Order } from "java:io.micronaut.core.annotation";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Named, Singleton, Provider } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaOptional } from "micronaut";
'''

    private final Recorder recorder = new Recorder()

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source) {
        ApplicationContext context = buildContext(IMPORTS + source)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    void "a bean is destroyed before what it was injected with: #dependent before #dependency"() {
        given:
        ApplicationContext context = contextOf("""
@Singleton
@OneObject
export class $dependent {
    @Inject
    private dependency!: $dependency;

    @Inject
    private recorder!: Recorder;

    @Value("\${foo.bar:default}")
    private value!: string;

    @PreDestroy
    close(): void {
        this.recorder.record("dependent");
    }
}

@Singleton
@OneObject
export class $dependency {
    @Inject
    private recorder!: Recorder;

    @PreDestroy
    close(): void {
        this.recorder.record("dependency");
    }
}
""")
        context.getBean(type(context, dependency))
        context.getBean(type(context, dependent))

        expect: "a value of the configuration is no dependency"
        context.getBeanDefinition(type(context, dependent)).requiredComponents == [type(context, dependency), Recorder] as Set

        when:
        context.close()

        then:
        recorded() == ["dependent", "dependency"]

        where:
        dependent  | dependency
        "Consumer" | "Producer"
        "Alpha"    | "Beta"
        "Beta"     | "Alpha"
    }

    void "a bean is destroyed before what its constructor, an injected method and DependsOn name, also through a factory"() {
        given:
        ApplicationContext context = contextOf('''
abstract class Closing {
    constructor(protected readonly recorder: Recorder) {
    }

    @PreDestroy
    close(): void {
        this.recorder.record(this.constructor.name);
    }
}

@Singleton
@OneObject
export class DataSource extends Closing {
    constructor(recorder: Recorder) {
        super(recorder);
    }
}

@Singleton
@OneObject
export class Cache extends Closing {
    constructor(recorder: Recorder) {
        super(recorder);
    }
}

@Singleton
@OneObject
export class Repository extends Closing {
    constructor(recorder: Recorder, dataSource: DataSource) {
        super(recorder);
    }
}

@Singleton
@OneObject
export class Service extends Closing {
    constructor(recorder: Recorder, repository: Repository) {
        super(recorder);
    }

    @Inject
    setCache(cache: Cache): void {
    }
}

export interface Channel {
    open(): void;
}

@Singleton
@OneObject
export class TopicChannel extends Closing implements Channel {
    constructor(recorder: Recorder) {
        super(recorder);
    }

    open(): void {
    }
}

@Singleton
@OneObject
export class QueueChannel extends Closing implements Channel {
    constructor(recorder: Recorder) {
        super(recorder);
    }

    open(): void {
    }
}

export class Consumer {
    constructor(private readonly recorder: Recorder) {
        recorder.record("Consumer created");
    }

    stop(): void {
        this.recorder.record("Consumer");
    }
}

@Factory
export class ConsumerFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Singleton
    @Bean({ preDestroy: "stop" })
    @DependsOn(Channel)
    consumer(): Consumer {
        return new Consumer(this.recorder);
    }
}
''')
        ["DataSource", "Cache", "Repository", "Service"].each { context.getBean(type(context, it)) }
        def consumer = context.getBean(type(context, "Consumer"))

        expect: "every implementation of the interface is there before the consumer"
        context.getBeanDefinition(type(context, "Consumer")).requiredComponents.contains(type(context, "Channel"))
        context.getActiveBeanRegistrations(type(context, "Channel")).size() == 2

        when:
        context.close()
        List<String> order = recorded() - ["Consumer created"]

        then:
        order.indexOf("Service") < order.indexOf("Repository")
        order.indexOf("Service") < order.indexOf("Cache")
        order.indexOf("Repository") < order.indexOf("DataSource")
        order.indexOf("Consumer") >= 0
        order.indexOf("Consumer") < order.indexOf("TopicChannel")
        order.indexOf("Consumer") < order.indexOf("QueueChannel")
    }

    void "DependsOn a type without a bean, beans without dependencies, and a cycle"() {
        given:
        List<String> names = (0..<6).collect { "Bean0$it".toString() }
        ApplicationContext context = contextOf('''
export interface Missing {
    open(): void;
}

@Singleton
@DependsOn(Missing)
export class Consumer {
}

abstract class Closing {
    @Inject
    protected recorder!: Recorder;

    @PreDestroy
    close(): void {
        this.recorder.record(this.constructor.name);
    }
}

@Singleton
@OneObject
export class Aardvark extends Closing {
}

@Singleton
@OneObject
export class Beta extends Closing {
    constructor(gamma: BeanProvider<Gamma>, aardvark: Aardvark) {
        super();
    }
}

@Singleton
@OneObject
export class Gamma extends Closing {
    constructor(beta: BeanProvider<Beta>) {
        super();
    }
}
''' + names.collect { """
@Singleton
@OneObject
export class $it extends Closing {
}
""" }.join(""))

        when:
        context.getBean(type(context, "Consumer"))

        then:
        def e = thrown(BeanInstantiationException)
        e.message.contains("depends on [app.Missing] but no bean of that type exists")

        when:
        names.reverse().each { context.getBean(type(context, it)) }
        ["Aardvark", "Beta", "Gamma"].each { context.getBean(type(context, it)) }
        context.close()

        then: "the cycle is broken at its first bean, so that what that one requires outlives it"
        recorded().findAll { it in ["Aardvark", "Beta", "Gamma"] } == ["Beta", "Aardvark", "Gamma"]

        and: "those that depend on nothing keep one order"
        recorded().findAll { it in names } == names
    }

    void "listeners of the shutdown run in their order"() {
        given:
        ApplicationContext context = contextOf('''
@Singleton
export class Hooks {
    @Inject
    private recorder!: Recorder;

    @Order(3)
    @EventListener
    closeProducer(event: ShutdownEvent): void {
        this.recorder.record("producer");
    }

    @Order(1)
    @EventListener
    stopConsumer(event: ShutdownEvent): void {
        this.recorder.record("consumer");
    }

    @Order(2)
    @EventListener
    flushDao(event: ShutdownEvent): void {
        this.recorder.record("dao");
    }
}

@Singleton
@Order(10)
export class ClassOrdered {
    @Inject
    private recorder!: Recorder;

    @EventListener
    onShutdown(event: ShutdownEvent): void {
        this.recorder.record("classOrdered");
    }

    @Order(0)
    @EventListener
    methodOverridesClass(event: ShutdownEvent): void {
        this.recorder.record("methodOverridesClass");
    }
}
''')
        ["Hooks", "ClassOrdered"].each { context.getBean(type(context, it)) }

        expect:
        context.getBeanDefinitions(ApplicationEventListener).collect { it.intValue(Order).orElse(0) }.sort() == [0, 1, 2, 3, 10]

        when:
        context.close()

        then:
        recorded() == ["methodOverridesClass", "consumer", "dao", "producer", "classOrdered"]
    }

    private static final String DEPENDENTS = '''
@Prototype
@OneObject
export class Inner {
    @Inject
    private recorder!: Recorder;

    @PreDestroy
    destroy(): void {
        this.recorder.record("Inner");
    }
}

@Prototype
@OneObject
export class Dependent {
    private readonly id: number;

    constructor(private readonly recorder: Recorder, private readonly inner: Inner) {
        this.id = recorder.next();
    }

    number(): number {
        return this.id;
    }

    @PreDestroy
    destroy(): void {
        this.recorder.record("Dependent " + this.id);
    }
}
'''

    void "the dependents of a bean that could not be created are destroyed, the last one first: #what"() {
        given:
        ApplicationContext context = contextOf(DEPENDENTS + """
$source
""")

        when:
        context.getBean(type(context, "Failing"))

        then:
        def e = thrown(BeanCreationException)
        e.message.contains("cannot be created") || e.cause.message.contains("cannot be created")
        recorded() == expected

        cleanup:
        context.close()

        where:
        what                                  | expected                                         | source
        "its constructor throws"              | ["Dependent 1", "Inner"]                         | '@Singleton @OneObject export class Failing { constructor(dependent: Dependent) { throw new Error("cannot be created"); } }'
        "a method after injection throws"     | ["Dependent 2", "Inner", "Dependent 1", "Inner"] | '@Singleton @OneObject export class Failing { @Inject private field!: Dependent; constructor(dependent: Dependent) { } @PostConstruct init(): void { throw new Error("cannot be created"); } }'
        "an async one is rejected"            | ["Dependent 1", "Inner"]                         | '@Prototype @OneObject export class Failing { constructor(dependent: Dependent) { } @PostConstruct async init(): Promise<void> { await Promise.resolve(); throw new Error("cannot be created"); } }'
        "a bean it depends on fails"          | ["Dependent 2", "Inner", "Dependent 1", "Inner"] | '@Prototype @OneObject export class Other { constructor(dependent: Dependent) { throw new Error("cannot be created"); } } @Singleton @OneObject export class Failing { constructor(dependent: Dependent, other: Other) { } }'
        "the method of a factory throws"      | ["ProductFactory"]                               | 'export class Failing { } @Prototype @OneObject @Factory export class ProductFactory { @Inject private recorder!: Recorder; @Prototype product(): Failing { throw new Error("cannot be created"); } @PreDestroy destroy(): void { this.recorder.record("ProductFactory"); } }'
    }

    void "a bean keeps its dependents where an optional bean, one of a list or one of a provider could not be created"() {
        given:
        ApplicationContext context = contextOf(DEPENDENTS.replace('private readonly inner: Inner', '') + '''
export class Disabled {
}

export class Element {
    constructor(private readonly label: string) {
    }

    name(): string {
        return this.label;
    }
}

@Factory
export class DisabledFactory {
    @Prototype
    disabled(dependent: Dependent): Disabled {
        throw new DisabledBeanException("disabled");
    }

    @Prototype
    @Named("disabled")
    disabledElement(dependent: Dependent): Element {
        throw new DisabledBeanException("disabled");
    }

    @Prototype
    @Named("enabled")
    enabled(): Element {
        return new Element("enabled");
    }
}

@Prototype
@OneObject
export class Failing {
    constructor(dependent: Dependent) {
        throw new Error("cannot be created");
    }
}

@Singleton
@OneObject
export class Optionally {
    constructor(private readonly dependent: Dependent, private readonly disabled: JavaOptional<Disabled>) {
    }

    state(): string {
        return this.dependent.number() + " " + this.disabled.isPresent();
    }
}

@Singleton
@OneObject
export class Listing {
    constructor(private readonly dependent: Dependent, private readonly elements: Element[]) {
    }

    state(): string {
        return this.dependent.number() + " " + this.elements.map(element => element.name()).join(",");
    }
}

@Singleton
@OneObject
export class Providing {
    private readonly failures: string[] = [];

    constructor(private readonly dependent: Dependent, provider: Provider<Failing>, beanProvider: BeanProvider<Failing>) {
        try {
            provider.get();
        } catch (e) {
            this.failures.push("Provider");
        }
        try {
            beanProvider.get();
        } catch (e) {
            this.failures.push("BeanProvider");
        }
    }

    state(): string {
        return this.dependent.number() + " " + this.failures.join(",");
    }
}
''')
        def bean = context.getBean(type(context, name))

        expect:
        bean.state() == state
        recorded() == failed

        when:
        context.destroyBean(type(context, name))

        then:
        recorded() == failed + ["Dependent 1"]

        cleanup:
        context.close()

        where:
        name         | state                      | failed
        "Optionally" | "1 false"                  | ["Dependent 2"]
        "Listing"    | "1 enabled"                | ["Dependent 2"]
        "Providing"  | "1 Provider,BeanProvider"  | ["Dependent 2", "Dependent 3"]
    }

    void "a prototype factory is destroyed after its method is called"() {
        given:
        ApplicationContext context = contextOf('''
@Prototype
@OneObject
export class Dependent {
    constructor(private readonly recorder: Recorder) {
        recorder.record("Dependent created");
    }

    @PreDestroy
    destroy(): void {
        this.recorder.record("Dependent destroyed");
    }
}

export class Made {
    constructor(private readonly dependent: Dependent) {
    }

    name(): string {
        return "made";
    }
}

@Prototype
@OneObject
@Factory
export class ProductFactory {
    constructor(private readonly recorder: Recorder) {
        recorder.record("ProductFactory created");
    }

    @Prototype
    made(dependent: Dependent): Made {
        this.recorder.record("product called");
        return new Made(dependent);
    }

    @PreDestroy
    destroy(): void {
        this.recorder.record("ProductFactory destroyed");
    }
}

@Singleton
@OneObject
export class Holder {
    constructor(private readonly product: Made) {
    }

    name(): string {
        return this.product.name();
    }
}
''')

        when:
        def holder = context.getBean(type(context, "Holder"))

        then:
        holder.name() == "made"
        recorded() == ["ProductFactory created", "Dependent created", "product called", "ProductFactory destroyed"]

        when:
        context.close()

        then: "the argument is destroyed with the product that holds it"
        recorded().drop(4) == ["Dependent destroyed"]
    }
}
