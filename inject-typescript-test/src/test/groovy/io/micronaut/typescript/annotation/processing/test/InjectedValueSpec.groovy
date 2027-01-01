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
import io.micronaut.context.BeanProvider
import io.micronaut.context.annotation.Value
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.validation.Constraint
import jakarta.validation.constraints.NotNull

/**
 * What the constructors and the injected methods of a bean are given: beans by a qualifier, containers of beans,
 * values of the configuration and beans that are registered while the application starts.
 */
class InjectedValueSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String THINGS = '''
import { BeanProvider } from "java:io.micronaut.context";
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Inject, Named, Provider, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const One = annotation(Qualifier);
export const PayBy = annotation<{ value: string }>(Qualifier);
export const Synchronous = annotation(Qualifier);
export const Asynchronous = annotation(Qualifier);

@Qualifier
class CylindersMembers {
    declare value: int;

    @NonBinding
    description?: string = "";
}
export const Cylinders = annotation(CylindersMembers);

export abstract class Thing {
    abstract name(): string;
}

@Singleton
@One
export class ThingOne extends Thing {
    name(): string {
        return "one";
    }
}

@Singleton
@Named("two")
export class ThingTwo extends Thing {
    name(): string {
        return "two";
    }
}

@Singleton
export abstract class AbstractThing extends Thing {
}

export interface Engine {
    start(): string;
}

@Singleton
@Cylinders({ value: 6, description: "6-cylinder V6 engine" })
export class V6Engine implements Engine {
    start(): string {
        return "V6";
    }
}

@Singleton
@Cylinders({ value: 8, description: "8-cylinder V8 engine" })
export class V8Engine implements Engine {
    start(): string {
        return "V8";
    }
}

export abstract class Processor {
    abstract name(): string;
}

@Singleton
@PayBy("credit")
@Synchronous
export class CreditProcessor extends Processor {
    name(): string {
        return "sync-credit";
    }
}

@Singleton
@PayBy("credit")
@Asynchronous
export class AsyncCreditProcessor extends Processor {
    name(): string {
        return "async-credit";
    }
}

@Singleton
@PayBy("transfer")
@Synchronous
export class TransferProcessor extends Processor {
    name(): string {
        return "sync-transfer";
    }
}

@Singleton
export class Alone {
    name(): string {
        return "alone";
    }
}

export class Missing {
}
'''

    void "a constructor is given beans by their qualifiers, containers of beans and providers"() {
        given:
        ApplicationContext context = buildContext(THINGS + '''
@Singleton
export class Consumer {
    constructor(@One private readonly one: Thing, @Named("two") private readonly two: Thing,
                @Cylinders({ value: 8 }) private readonly engine: Engine,
                @PayBy("credit") @Asynchronous private readonly asyncCredit: Processor,
                @PayBy("credit") @Synchronous private readonly syncCredit: Processor,
                @PayBy("transfer") @Synchronous private readonly transfer: Processor,
                private readonly things: Thing[], private readonly byName: Map<string, Processor>,
                private readonly beanProvider: BeanProvider<Alone>, private readonly provider: Provider<Alone>,
                private readonly missing: Missing | null) {
    }

    names(): string {
        return [this.one, this.two, this.asyncCredit, this.syncCredit, this.transfer, this.beanProvider.get(), this.provider.get()].map(it => it.name()).join(" ");
    }

    engineName(): string {
        return this.engine.start();
    }

    all(): string {
        return `${this.things.map(it => it.name()).sort().join("+")} ${this.byName.size} ${this.missing}`;
    }
}
''')
        def consumer = getBean(context, "app.Consumer")
        def definition = getBeanDefinition(context, "app.Consumer")
        def arguments = definition.constructor.arguments

        expect:
        consumer.names() == "one two async-credit sync-credit sync-transfer alone alone"
        consumer.engineName() == "V8"

        and: "a bean that is abstract is none of a list, and a bean that is not there is null"
        consumer.all() == "one+two 3 null"

        and:
        (0..5).every { arguments[it].annotationMetadata.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).isPresent() }
        arguments[8].type == BeanProvider
        arguments[8].typeParameters[0].type.name == "app.Alone"
        arguments[9].type.name == "jakarta.inject.Provider"
        arguments[9].isProvider()
        definition.requiredComponents.contains(context.classLoader.loadClass("app.Alone"))

        cleanup:
        context.close()
    }

    void "an injected method is given beans by their qualifiers and containers of beans"() {
        given:
        ApplicationContext context = buildContext(THINGS + '''
@Singleton
export class Consumer {
    private one: Thing | null = null;
    private two: Thing | null = null;
    private things: Thing[] = [];
    private processors: Map<string, Processor> = new Map();

    @Inject
    setOne(@One one: Thing): void {
        this.one = one;
    }

    @Inject
    setTwo(@Named("two") two: Thing): void {
        this.two = two;
    }

    @Inject
    setAll(things: Thing[], processors: Map<string, Processor>): void {
        this.things = things;
        this.processors = processors;
    }

    names(): string {
        return `${this.one?.name()} ${this.two?.name()} ${this.things.map(it => it.name()).sort().join("+")} ${this.processors.size}`;
    }
}
''')
        def injected = getBeanDefinition(context, "app.Consumer").injectedMethods.findAll { it.arguments.length == 1 }

        expect:
        getBean(context, "app.Consumer").names() == "one two one+two 3"
        injected*.name.sort() == ["setOne", "setTwo"]
        injected.every { it.arguments[0].annotationMetadata.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).isPresent() }

        cleanup:
        context.close()
    }

    void "a method that Micronaut calls as it creates the bean returns nothing"() {
        expect:
        buildErrors("app", '''
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { ApplicationContext } from "java:io.micronaut.context";

@Singleton
export class Builder {
    private context: ApplicationContext | null = null;

    @Inject
    withContext(context: ApplicationContext): Builder {
        this.context = context;
        return this;
    }

    @PostConstruct
    start(): string {
        return "started";
    }

    @PostConstruct
    async later(): Promise<void> {
    }

    @PostConstruct
    async counted(): Promise<number> {
        return 1;
    }
}
''')*.replaceAll(" is called.*", "").toSet() == ["app/source.ts:11: The method [withContext] of the class [app.Builder]", "app/source.ts:17: The method [start] of the class [app.Builder]",
            // a promise of something has something to return too
            "app/source.ts:26: The method [counted] of the class [app.Builder]"] as Set
    }

    void "a constructor takes what the superclass takes, a Java type of the framework and an annotated parameter"() {
        given:
        ApplicationContext context = buildContext('''
import { Client } from "java:io.micronaut.http.client.annotation";
import type { HttpClient } from "java:io.micronaut.http.client";
import { Creator } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { NotNull } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Singleton
export class Dependency {
    name(): string {
        return "dependency";
    }
}

export class Processor {
    protected prefix = "base";

    process(value: string): string {
        return `${this.prefix}:${this.transform(value)}`;
    }

    transform(value: string): string {
        return value;
    }
}

export class Base extends Processor {
    constructor(@NotNull({ message: "test" }) protected readonly dependency: Dependency) {
        super();
    }
}

@Singleton
export class Child extends Base {
    protected override prefix = "child";

    override process(value: string): string {
        return super.process(value) + " with " + this.dependency.name();
    }

    override transform(value: string): string {
        return value.toUpperCase();
    }
}

@Singleton
export class MainService {
    constructor(@Client("/") private readonly client: HttpClient) {
    }

    hasClient(): boolean {
        return this.client != null;
    }
}

@Singleton
export class Engine {
    constructor(readonly cylinders: int) {
    }

    @Creator
    static getDefault(): Engine {
        return new Engine(8);
    }

    count(): int {
        return this.cylinders;
    }
}
''', ["micronaut.server.port": -1], true)
        context.getBean(EmbeddedServer).start()
        def child = getBeanDefinition(context, "app.Child")
        def main = getBeanDefinition(context, "app.MainService")
        Class<?> processor = context.classLoader.loadClass("app.Processor")

        expect: "the constructor of the superclass is the injection point of a class without one"
        child.constructor.arguments*.name == ["dependency"]
        child.constructor.arguments[0].type.name == "app.Dependency"
        child.constructor.arguments[0].annotationMetadata.stringValue(NotNull, "message").get() == "test"
        child.constructor.arguments[0].annotationMetadata.getAnnotationNamesByStereotype(Constraint) == [NotNull.name]

        and: "a class the bean extends is a supertype of its Java type"
        processor.isAssignableFrom(getBean(context, "app.Child").class)
        context.getBean(processor).process("abc") == "child:ABC with dependency"
        context.getBean(processor).transform("abc") == "ABC"

        and:
        main.constructor.arguments[0].type.name == "io.micronaut.http.client.HttpClient"
        main.constructor.arguments[0].annotationMetadata.stringValue("io.micronaut.http.client.annotation.Client").get() == "/"
        getBean(context, "app.MainService").hasClient()

        and: "a static method creates the bean"
        getBean(context, "app.Engine").count() == 8

        cleanup:
        context.close()
    }

    void "a value of the configuration in a field, and in the method of a factory"() {
        given:
        String source = '''
import { Bean, Factory, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class A {
    @Value("${foo.bar}")
    private port: int = 0;

    read(): int {
        return this.port;
    }
}

export class B {
    constructor(private readonly port: int) {
    }

    read(): int {
        return this.port;
    }
}

export class C {
    constructor(private readonly b: B, private readonly port: int) {
    }

    read(): string {
        return `${this.b.read()} ${this.port}`;
    }
}

@Factory
export class MyFactory {
    @Bean
    newB(@Value("${foo.bar}") port: int): B {
        return new B(port);
    }

    @Bean
    newC(b: B, @Value("${foo.bar}") port: int): C {
        return new C(b, port);
    }
}
'''
        ApplicationContext context = buildContext(source, ["foo.bar": "8080"])
        def definition = buildBeanDefinition("app", "A", source)

        expect:
        definition.injectedFields.any { it.annotationMetadata.stringValue(Value).get() == '${foo.bar}' }
        getBean(context, "app.A").read() == 8080
        getBean(context, "app.B").read() == 8080
        getBean(context, "app.C").read() == "8080 8080"

        cleanup:
        context.close()
    }

    void "beans that are created as the application starts register beans, in their order"() {
        given:
        java('''
package registered;

public interface Bazz {
    int getNum();
}
''', '''
package registered;

public class Bar {
    private final String name;

    public Bar(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }
}
''', '''
package registered;

import io.micronaut.context.BeanDefinitionRegistry;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.inject.qualifiers.PrimaryQualifier;
import io.micronaut.inject.qualifiers.Qualifiers;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

public final class Registrations {
    public static final List<String> RUN = new CopyOnWriteArrayList<>();

    private Registrations() {
    }

    public static void primary(BeanDefinitionRegistry registry) {
        RUN.add("primary");
        registry.registerBeanDefinition(RuntimeBeanDefinition.builder(Bar.class, () -> new Bar("primary")).qualifier(PrimaryQualifier.instance()).build());
    }

    public static void another(BeanDefinitionRegistry registry) {
        RUN.add("another");
        registry.registerBeanDefinition(RuntimeBeanDefinition.builder(Bar.class, () -> new Bar("another")).qualifier(Qualifiers.byName("another")).build());
    }

    public static void bazz(BeanDefinitionRegistry registry) {
        RUN.add("bazz");
        registry.registerBeanDefinition(RuntimeBeanDefinition.builder(Bazz.class, (Supplier<Bazz>) () -> () -> 1).named("test").build());
        registry.registerBeanDefinition(RuntimeBeanDefinition.builder(Bazz.class, (Supplier<Bazz>) () -> () -> 2).named("test2").build());
    }
}
''')
        ApplicationContext context = buildContext('''
import type { BeanDefinitionRegistry } from "java:io.micronaut.context";
import { Context } from "java:io.micronaut.context.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Named, Singleton } from "java:jakarta.inject";
import { Bar, Bazz, Registrations } from "java:registered";

@Singleton
export class RuntimeFoo {
    constructor(private readonly bar: Bar, @Named("another") private readonly another: Bar, @Named("test2") private readonly bazz: Bazz) {
    }

    read(): string {
        return `${this.bar.getName()} ${this.another.getName()} ${this.bazz.getNum()}`;
    }
}

@Context
@Order(-10)
@OneObject
export class RegistrarA {
    constructor(registry: BeanDefinitionRegistry) {
        Registrations.primary(registry);
    }
}

@Context
@Order(-15)
@OneObject
export class RegistrarB {
    constructor(registry: BeanDefinitionRegistry) {
        Registrations.another(registry);
    }
}

@Context
@OneObject
export class RegistrarC {
    constructor(registry: BeanDefinitionRegistry) {
        Registrations.bazz(registry);
    }
}
''')
        def run = context.classLoader.loadClass("registered.Registrations").RUN

        expect: "a bean with one object runs its constructor once, as it is created"
        run as List == ["another", "primary", "bazz"]
        getBean(context, "app.RuntimeFoo").read() == "primary another 2"

        cleanup:
        context.close()
    }

    void "a factory above the class it makes destroys what it made"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Factory
export class ConnectionFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Bean({ preDestroy: "stop" })
    @Singleton
    connection(): Connection {
        return new Connection(this.recorder);
    }
}

export class Connection {
    constructor(private readonly recorder: Recorder) {
    }

    stop(): void {
        this.recorder.record("stopped");
    }

    open(): boolean {
        return true;
    }
}

@Singleton
export class Recorded {
    constructor(readonly recorder: Recorder) {
    }
}
''', [:], false)
        def recorder = context.getBean(io.micronaut.typescript.annotation.processing.test.fixture.Recorder)
        def connection = getBean(context, "app.Connection")

        expect:
        connection.open()
        recorder.recorded().isEmpty()

        when:
        context.destroyBean(connection)

        then:
        recorder.recorded().any { it.startsWith("stopped") }

        cleanup:
        context.close()
    }

    void "a class imports Java classes and has them annotated"() {
        given:
        java('''
package imported;

public class Bean {
    private String name;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
''')
        ApplicationContext context = buildContext('''
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Bean } from "java:imported";
import { Introspected } from "java:io.micronaut.core.annotation";

@ClassImport({ classes: [Bean], annotate: [Introspected] })
export class Application {
}

@ClassImport({ classNames: ["imported.Bean"], annotateNames: ["jakarta.inject.Singleton"] })
export class Beans {
}
''')
        Class<?> bean = context.classLoader.loadClass("imported.Bean")

        expect:
        context.classLoader.loadClass('app.$imported_Bean$Introspection').newInstance() instanceof BeanIntrospectionReference
        context.containsBean(bean)

        cleanup:
        context.close()
    }

    @Override
    protected void configureContext(io.micronaut.context.ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(new io.micronaut.typescript.annotation.processing.test.fixture.Recorder())
    }
}
