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

import io.micronaut.aop.Intercepted
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ProxyBeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import reactor.core.publisher.Flux

import java.util.concurrent.TimeUnit

/**
 * Advice on a factory written in TypeScript and on what its methods make, and the methods of what they make.
 */
class AdvisedFactorySpec extends AbstractTypeScriptTypeElementSpec {

    private static final String TX = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, EachProperty, Executable, Factory, Parameter, Prototype, Type } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";

export const Tx = annotation(Around);

@Singleton
@InterceptorBean(Tx)
export class TxInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("tx " + context.getMethodName());
        const result = context.proceed();
        return typeof result === "string" ? `tx(${result})` : result;
    }
}
'''

    private final Recorder recorder = new Recorder()
    private Map<String, AnnotationMapper> mappers = [:]

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:], boolean allBeans = false) {
        ApplicationContext context = buildContext(source, properties, allBeans)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    void "advice on the class of a factory runs around its methods and not around what they make"() {
        given:
        ApplicationContext context = contextOf(TX + '''
export class Made {
    constructor(private readonly made: string) {
    }

    name(): string {
        return this.made;
    }
}

@Factory
@Tx
export class MyFactory {
    @Bean
    @Executable
    made(): Made {
        return new Made("made");
    }
}
''')
        BeanDefinition definition = getBeanDefinition(context, "app.MyFactory")

        expect:
        definition.executableMethods*.name == ["made"]
        getBean(context, "app.Made").name() == "made"
        !(getBean(context, "app.Made") instanceof Intercepted)

        and: "the method was called through the advice, by each event loop that has it make its own"
        recorded().unique() == ["tx made"]

        cleanup:
        context.close()
    }

    void "an annotation mapper makes a factory with advice"() {
        given:
        java('''
package mapped;

import io.micronaut.aop.*;
import jakarta.inject.Singleton;
import java.util.*;

@Singleton
public class SingletonInterceptor implements MethodInterceptor<Object, Object> {
    private final Map<Object, Object> made = new HashMap<>();

    @Override
    public synchronized Object intercept(MethodInvocationContext<Object, Object> context) {
        return made.computeIfAbsent(context.getExecutableMethod(), ignored -> context.proceed());
    }
}
''')
        mappers["app.TestConfiguration"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "app.TestConfiguration"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(Factory).build(), AnnotationValue.builder("app.SingletonAdvice").build()]
            }
        }
        ApplicationContext context = contextOf(TX + '''
import { SingletonInterceptor } from "java:mapped";

export const SingletonAdvice = annotation(Around, Type(SingletonInterceptor));
export const TestConfiguration = annotation();

export class MyBean {
    constructor(readonly label: string) {
    }

    getLabel(): string {
        return this.label;
    }
}

@TestConfiguration
export class MyConfiguration {
    @Bean
    myBean(): MyBean {
        return new MyBean("default");
    }
}
''')
        def configuration = getBean(context, "app.MyConfiguration")

        expect:
        context.getBeanDefinition(context.classLoader.loadClass("app.MyConfiguration")).hasAnnotation(Factory)
        configuration instanceof Intercepted
        getBean(context, "app.MyBean").getLabel() == "default"
        configuration.myBean().is(configuration.myBean())

        cleanup:
        context.close()
    }

    void "advice on a method of a factory that makes a Java interface implements all of its methods"() {
        given:
        java('''
package sessions;

public interface Base<T> {
    T find(String id);

    default String described(String id) {
        return "found " + find(id);
    }
}
''', '''
package sessions;

public interface Session extends Base<String>, AutoCloseable {
    <E> E all(E first);

    boolean isOpen();

    @Override
    void close();
}
''')
        String source = TX + '''
import { Session } from "java:sessions";

@Factory
export class Sessions {
    @Tx
    @Singleton
    session(): Session {
        return new TypeScriptSession();
    }
}

export interface TypeScriptSession extends Session {
}

export class TypeScriptSession implements Session.Required {
    private open = true;

    find(id: string): string {
        return "session " + id;
    }

    all<E>(first: E): E {
        return first;
    }

    isOpen(): boolean {
        return this.open;
    }

    close(): void {
        this.open = false;
    }
}

@Singleton
export class Using {
    constructor(private readonly session: Session) {
    }

    use(): string {
        return this.session.find("1") + " " + this.session.isOpen();
    }
}
'''
        BeanDefinition definition = buildBeanDefinitions("app", source).find { it.key.startsWith('$Sessions$Session0$Definition$Intercepted') }.value
        ApplicationContext context = contextOf(source)
        def session = context.getBean(context.classLoader.loadClass("sessions.Session"))

        expect:
        definition.proxy
        definition instanceof ProxyBeanDefinition
        ["find", "all", "isOpen", "close"].every { String name -> definition.beanType.declaredMethods.any { it.name == name } }
        session.find("1") == "tx(session 1)"
        session.all(5) == 5
        session.isOpen()
        session.described("2") == "tx(found session 2)"

        and: "a TypeScript class is given what has the advice"
        getBean(context, "app.Using").use() == "tx(session 1) true"

        cleanup:
        context?.close()
    }

    void "advice on what a factory makes by an interface of TypeScript, on every event loop"() {
        given:
        ApplicationContext context = contextOf(TX + '''
export interface Engine {
    start(): string;
}

export class V8 implements Engine {
    private starts = 0;

    start(): string {
        return "V8 " + ++this.starts;
    }
}

@Factory
export class Engines {
    @Tx
    @Singleton
    engine(): Engine {
        return new V8();
    }
}

@Singleton
export class Car {
    constructor(private readonly engine: Engine) {
    }

    drive(): string {
        return this.engine.start();
    }
}
''')
        def engine = getBean(context, "app.Engine")
        def car = getBean(context, "app.Car")
        def loops = eventLoops(context).loops()

        expect:
        engine instanceof Intercepted
        loops.collect { loop -> loop.submit { engine.start() }.get(5, TimeUnit.SECONDS) } == ["tx(V8 1)", "tx(V8 1)"]
        loops.collect { loop -> loop.submit { car.drive() }.get(5, TimeUnit.SECONDS) } == ["tx(V8 2)", "tx(V8 2)"]

        cleanup:
        context.close()
    }

    void "the methods of what an executable factory method makes are executable, also those of Java interfaces"() {
        given:
        java('''
package clients;

import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

public interface Clients {
    interface HttpClient {
        Publisher retrieve();
    }

    interface StreamingHttpClient extends HttpClient {
        Publisher<byte[]> stream();
    }

    interface ReactorHttpClient extends HttpClient {
        @Override
        Flux retrieve();
    }

    interface ReactorStreamingHttpClient extends StreamingHttpClient, ReactorHttpClient {
        @Override
        Flux<byte[]> stream();
    }

    interface MyClient extends ReactorStreamingHttpClient {
        byte[] blocking();
    }
}
''', '''
package clients;

public interface SomeInterface {
    String goDog();

    default String go() {
        return "go";
    }
}
''')
        String source = TX + '''
import { Clients, SomeInterface } from "java:clients";

export class MyClass implements SomeInterface.Required {
    goDog(): string {
        return "go dog";
    }
}

@Factory
export class MyFactory {
    @Singleton
    @Executable
    myClass(): MyClass {
        return new MyClass();
    }

    @Singleton
    @Executable
    myClient(): Clients.MyClient {
        throw new Error("not made");
    }
}
'''
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", source)
        BeanDefinition client = definitions.find { it.key.startsWith('$MyFactory$MyClient') }.value
        ApplicationContext context = contextOf(source)
        BeanDefinition made = getBeanDefinition(context, "app.MyClass")
        def instance = getBean(context, "app.MyClass")

        expect:
        made.findMethod("go").get().invoke(instance) == "go"
        made.findMethod("goDog").get().invoke(instance) == "go dog"

        and:
        client.getRequiredMethod("retrieve").returnType.type == Flux
        client.getRequiredMethod("stream").returnType.type == Flux
        client.getRequiredMethod("stream").returnType.typeParameters[0].type == byte[]
        client.getRequiredMethod("retrieve").returnType.typeParameters*.type == [Object]
        client.getRequiredMethod("blocking").returnType.type == byte[]

        cleanup:
        context?.close()
    }

    void "beans a factory makes for each name of the configuration, refreshable and with advice, each reach their own"() {
        given:
        ApplicationContext context = contextOf(TX + '''
export interface OtherInterface {
    doStuff(): string;
}

export interface NamedInterface {
    doStuff(): string;
}

export class Answering implements OtherInterface, NamedInterface {
    constructor(private readonly name: string) {
    }

    doStuff(): string {
        return this.name;
    }
}

@Singleton
export class OtherBean {
    @Inject
    @Named("first")
    private first!: OtherInterface;

    @Inject
    @Named("second")
    private second!: OtherInterface;

    @Inject
    @Named("two")
    private two!: NamedInterface;

    both(): string {
        return this.first.doStuff() + " " + this.second.doStuff() + " " + this.two.doStuff();
    }
}

@Factory
export class NamedFactory {
    @EachProperty({ value: "aop.test.named", primary: "default" })
    @Refreshable
    namedInterface(@Parameter name: string): NamedInterface {
        return new Answering(name);
    }

    @Named("first")
    @Tx
    @Singleton
    first(): OtherInterface {
        return new Answering("first");
    }

    @Named("second")
    @Tx
    @Singleton
    second(): OtherInterface {
        return new Answering("second");
    }

    @EachProperty("other.interfaces")
    third(@Parameter name: string): OtherInterface {
        return new Answering(name);
    }
}
''', ["aop.test.named.default": 0, "aop.test.named.one": 1, "aop.test.named.two": 2, "micronaut.server.port": -1], true)
        Class<?> named = context.classLoader.loadClass("app.NamedInterface")

        expect:
        context.getBean(named) instanceof Intercepted
        context.getBean(named).doStuff() == "default"
        context.getBean(named, Qualifiers.byName("one")).doStuff() == "one"
        context.getBean(named, Qualifiers.byName("two")).doStuff() == "two"
        context.getBeansOfType(named).size() == 3
        context.getBeansOfType(named).every { it instanceof Intercepted }
        getBean(context, "app.OtherBean").both() == "tx(first) tx(second) two"

        cleanup:
        context.close()
    }

    void "a prototype interceptor of each bean is given the qualifier of its target"() {
        given:
        ApplicationContext context = contextOf('''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import type { Qualifier } from "java:io.micronaut.context";
import { EachBean, EachProperty, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Transactional = annotation(Around);

@EachProperty({ value: "mydatasources", primary: "default" })
export class MyDataSource {
    xyz = "";

    constructor(@Parameter readonly name: string) {
    }
}

@EachBean(MyDataSource)
@Transactional
export class MyTransactionalConnection {
    catalog(): string {
        return "unintercepted";
    }
}

@Prototype
@InterceptorBean(Transactional)
export class MyInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly qualifier: Qualifier<any>) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        return this.qualifier.toString();
    }
}

@Singleton
export class MyBean {
    constructor(@Named("default") private readonly first: MyTransactionalConnection, @Named("foo") private readonly foo: MyTransactionalConnection) {
    }

    catalogs(): string {
        return this.first.catalog() + " " + this.foo.catalog();
    }
}
''', ["mydatasources.default.xyz": "111", "mydatasources.foo.xyz": "111", "mydatasources.bar.xyz": "111"])

        expect:
        getBean(context, "app.MyBean").catalogs() == "@Named('default') @Named('foo')"
        context.getBean(context.classLoader.loadClass("app.MyTransactionalConnection"), Qualifiers.byName("bar")).catalog() == "@Named('bar')"

        cleanup:
        context.close()
    }
}
