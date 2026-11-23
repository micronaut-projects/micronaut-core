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

import io.micronaut.aop.InterceptedProxy
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.BeanResolutionContext
import io.micronaut.context.BeanResolutionCustomizer
import io.micronaut.core.type.Argument
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.http.context.event.HttpRequestTerminatedEvent
import io.micronaut.http.simple.SimpleHttpRequest
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.runtime.context.scope.refresh.RefreshEvent
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * A TypeScript bean behind a proxy that is a Java object of its own: advice that asks for a proxy of a target, and the
 * scopes that put one in front of a bean.
 */
class ProxyTargetSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, AroundConstruct, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { Interceptor, InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, EachBean, EachProperty, Executable, Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Refreshable, ScopedProxy, ThreadLocal } from "java:io.micronaut.runtime.context.scope";
import { RequestScope } from "java:io.micronaut.runtime.http.scope";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Scope, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";
'''

    private static final String SCOPE = '''
package scopes;

import io.micronaut.context.scope.*;
import io.micronaut.context.exceptions.*;
import io.micronaut.inject.BeanIdentifier;
import jakarta.inject.Singleton;
import java.util.*;
import java.util.concurrent.*;

@Singleton
public class KeptCustomScope implements CustomScope<Kept> {
    public final Map<BeanIdentifier, CreatedBean<?>> beans = new ConcurrentHashMap<>();
    public int depth;
    public int maxDepth;

    @Override
    public Class<Kept> annotationType() {
        return Kept.class;
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized <T> T getOrCreate(BeanCreationContext<T> context) {
        depth++;
        maxDepth = Math.max(depth, maxDepth);
        try {
            CreatedBean<?> bean = beans.get(context.id());
            if (bean == null) {
                bean = context.create();
                beans.put(context.id(), bean);
            }
            return (T) bean.bean();
        } finally {
            depth--;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<T> remove(BeanIdentifier identifier) {
        CreatedBean<?> bean = beans.remove(identifier);
        if (bean == null) {
            return Optional.empty();
        }
        bean.close();
        return Optional.of((T) bean.bean());
    }
}
'''

    private static final String KEPT = '''
package scopes;

import io.micronaut.aop.Around;
import io.micronaut.runtime.context.scope.ScopedProxy;
import jakarta.inject.Scope;
import java.lang.annotation.*;

@Scope
@PROXY@
@Retention(RetentionPolicy.RUNTIME)
public @interface Kept {
}
'''

    private final Recorder recorder = new Recorder()
    private BeanResolutionCustomizer customizer

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        if (customizer != null) {
            contextBuilder.beanResolutionCustomizer(customizer)
        }
        contextBuilder.singletons(recorder)
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    private static final Map<String, Object> SERVER = ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2]

    void "a proxy advises the calls of Java and of TypeScript and the target runs the methods of the life of the bean: #options"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
export const Traced = annotation(Around({ $options }));

@Singleton
@InterceptorBean(Traced)
export class TracedInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("traced " + context.getMethodName());
        return context.proceed();
    }
}

@Singleton
@OneObject
@Traced
export class Service {
    private count: int = 0;

    @Inject
    private recorder!: Recorder;

    @PostConstruct
    init(): void {
        this.count++;
    }

    hello(): string {
        return "hello " + this.count;
    }

    nothing(): void {
        this.recorder.record("nothing");
    }

    twice(): string {
        return this.hello() + " " + this.hello();
    }

    @PreDestroy
    close(): void {
        this.recorder.record("close");
    }
}

@Singleton
export class Client {
    constructor(private readonly service: Service) {
    }

    greet(): string {
        return this.service.hello() + (this.service instanceof Service ? " of a Service" : " of something else");
    }
}

@Singleton
export class Later {
    @Inject
    private service!: Service;

    greet(): string {
        return this.service.hello();
    }
}
""")
        def service = getBean(context, "app.Service")
        BeanDefinition definition = getBeanDefinition(context, "app.Service")

        expect:
        service instanceof InterceptedProxy
        !(service.interceptedTarget() instanceof InterceptedProxy)
        definition.postConstructMethods*.name == ["init"]
        definition.preDestroyMethods*.name == ["close"]

        when:
        service.nothing()

        then:
        recorded() == ["traced nothing", "nothing"]

        and: "the method that runs after injection has run once, on the object of the target"
        service.hello() == "hello 1"
        service.interceptedTarget().hello() == "hello 1"
        getBean(context, "app.Client").greet() == "hello 1 of a Service"
        getBean(context, "app.Later").greet() == "hello 1"
        recorded().drop(2) == ["traced hello"] * 3

        and: "a call the target makes to itself is not advised, as in Java"
        service.twice() == "hello 1 hello 1"
        recorded().drop(5) == ["traced twice"]

        when:
        context.close()

        then:
        recorded().count("close") == 1

        where:
        options << [
            "proxyTarget: true",
            "proxyTarget: true, lazy: true",
            "proxyTarget: true, lazy: true, cacheableLazyTarget: true",
            "proxyTarget: true, hotswap: true",
            "proxyTarget: true, lazyInterceptorsPerTarget: true",
            "proxyTarget: true, lazy: true, hotswap: true, cacheableLazyTarget: true, lazyInterceptorsPerTarget: true"
        ]
    }

    void "advice on a method alone with a proxy of a target: the life of the target #where"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
export const Traced = annotation(Around({ proxyTarget: true }));

@Singleton
@InterceptorBean(Traced)
export class TracedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "traced " + context.proceed();
    }
}

@Singleton
@OneObject
export class Service {
    private count: int = 0;

    ${first ? LIFE : ''}

    @Traced
    hello(): string {
        return "hello " + this.count;
    }

    plain(): string {
        return "plain " + this.count;
    }

    ${first ? '' : LIFE}
}
""")
        def service = getBean(context, "app.Service")

        expect:
        service.hello() == "traced hello 1"
        service.plain() == "plain 1"
        getBeanDefinition(context, "app.Service").postConstructMethods.size() == 1

        when:
        context.close()

        then:
        recorded() == ["close"]

        where:
        where          | first
        "before it"    | true
        "after it"     | false
    }

    private static final String LIFE = '''
    @Inject
    private recorder!: Recorder;

    @PostConstruct
    init(): void {
        this.count++;
    }

    @PreDestroy
    close(): void {
        this.recorder.record("close");
    }
'''

    void "a proxy that swaps its target reaches the new one, also from TypeScript"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const Traced = annotation(Around({ proxyTarget: true, hotswap: true }));

@Singleton
@InterceptorBean(Traced)
export class TracedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "traced " + context.proceed();
    }
}

@Prototype
@OneObject
@Traced
export class Service {
    private number: int = 0;

    constructor(private readonly recorder: Recorder) {
    }

    @PostConstruct
    init(): void {
        this.number = this.recorder.next();
    }

    hello(): string {
        return "hello " + this.number;
    }
}

@Singleton
export class Client {
    greet(service: Service): string {
        return service.hello();
    }
}
''')
        def service = getBean(context, "app.Service")
        def client = getBean(context, "app.Client")
        def next = context.getProxyTargetBean(type(context, "Service"), null)
        String before = service.hello()

        when:
        def old = service.swap(next)

        then:
        old != null
        before != service.hello()
        service.hello() == "traced " + next.hello()
        client.greet(service) == "traced " + next.hello()

        cleanup:
        context.close()
    }

    void "a prototype interceptor is one for each target, and each bean behind a proxy is destroyed with its own: #scope"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
export const Traced = annotation(Around({ proxyTarget: true, lazyInterceptorsPerTarget: true }), InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }),
    InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY }));

@Prototype
@OneObject
@InterceptorBinding({ value: Traced, kind: InterceptorKind.AROUND })
@InterceptorBinding({ value: Traced, kind: InterceptorKind.POST_CONSTRUCT })
@InterceptorBinding({ value: Traced, kind: InterceptorKind.PRE_DESTROY })
export class Interceptors implements MethodInterceptor.Required<any, any> {
    private readonly id: int;

    constructor(private readonly recorder: Recorder) {
        this.id = recorder.next();
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(this.id + ":" + context.getKind().name());
        return context.proceed();
    }

    @PreDestroy
    end(): void {
        this.recorder.record(this.id + ":destroyed");
    }
}

@$scope
@OneObject
@Traced
export class Service {
    @Inject
    private recorder!: Recorder;

    hello(): string {
        return "hello";
    }

    @PreDestroy
    close(): void {
        this.recorder.record("close");
    }
}
""", SERVER, true)
        def service = context.getBean(type(context, "Service"))

        when:
        service.hello()

        then: "the proxy has none of its own"
        recorded() == ["1:POST_CONSTRUCT", "1:AROUND"]

        when: "the target is replaced"
        if (scope == "Refreshable") {
            context.publishEvent(new RefreshEvent())
        }
        def again = scope == "Prototype" ? context.getBean(type(context, "Service")) : service
        again.hello()
        List<String> first = recorded().findAll { it.startsWith("1:") }
        List<String> second = recorded().findAll { it.startsWith("2:") }

        then:
        second == (scope == "Singleton" ? [] : ["2:POST_CONSTRUCT", "2:AROUND"])
        first == ["1:POST_CONSTRUCT", "1:AROUND"] + (scope == "Refreshable" ? ["1:PRE_DESTROY", "1:destroyed"] : scope == "Singleton" ? ["1:AROUND"] : [])
        recorded().count("close") == (scope == "Refreshable" ? 1 : 0)

        when:
        context.destroyBean(again)
        context.close()

        then: "the target goes before its interceptors"
        recorded().contains("close")
        recorded().indexOf("close") < recorded().findIndexOf { it.endsWith(":destroyed") }

        where:
        scope << ["Singleton", "Prototype", "Refreshable"]
    }

    void "a proxy of a bean there is one of for each name proceeds to the target of its name: lazy #lazy, primary #primary"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
export const Labelled = annotation(Around({ proxyTarget: true, lazy: $lazy }));

@Singleton
@InterceptorBean(Labelled)
export class LabelInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "[x] " + context.proceed();
    }
}

@EachProperty({ value: "labelled-channels"${primary ? ', primary: "sms"' : ''} })
export class ChannelConfiguration {
    sender = "";

    constructor(@Parameter readonly name: string) {
    }
}

@EachBean(ChannelConfiguration)
@Labelled
export class Channel {
    constructor(private readonly configuration: ChannelConfiguration) {
    }

    send(message: string): string {
        return message + " from " + this.configuration.sender;
    }
}
""", ["labelled-channels.sms.sender": "Fred", "labelled-channels.email.sender": "Bob"])
        Class<?> channel = type(context, "Channel")
        def sms = context.getBean(channel, Qualifiers.byName("sms"))
        def email = context.getBean(channel, Qualifiers.byName("email"))

        expect:
        sms instanceof InterceptedProxy
        sms.send("Hello") == "[x] Hello from Fred"
        email.send("Hello") == "[x] Hello from Bob"
        context.getBean(channel, Qualifiers.byName("sms")).is(sms)
        context.getBean(channel, Qualifiers.byName("email")).is(email)
        !(context.getProxyTargetBean(channel, Qualifiers.byName("sms")) instanceof InterceptedProxy)
        context.getProxyTargetBean(channel, Qualifiers.byName("sms")).is(sms.interceptedTarget())

        cleanup:
        context.close()

        where:
        lazy  | primary
        false | false
        false | true
        true  | false
        true  | true
    }

    void "a refreshable bean behind a proxy with advice, whose text is that of its target"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const Traced = annotation(Around({ proxyTarget: true }));

@Singleton
@InterceptorBean(Traced)
export class TracedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "traced " + context.proceed();
    }
}

@Refreshable
@OneObject
export class Weather {
    private forecast = "";

    constructor(private readonly recorder: Recorder) {
    }

    @PostConstruct
    init(): void {
        this.forecast = "forecast " + this.recorder.next();
    }

    @Traced
    latest(): string {
        return this.forecast;
    }

    toString(): string {
        return "weather of " + this.forecast;
    }

    @PreDestroy
    close(): void {
        this.recorder.record("closed " + this.forecast);
    }
}

export class Parent {
    toString(): string {
        return "inherited";
    }
}

@Refreshable
export class Inheriting extends Parent {
    plain(): string {
        return "plain";
    }
}

@Refreshable
export class Plain {
    plain(): string {
        return "plain";
    }
}

@Singleton
export class Station {
    constructor(private readonly weather: Weather) {
    }

    report(): string {
        return this.weather.latest();
    }
}
''', SERVER, true)
        def weather = getBean(context, "app.Weather")
        def station = getBean(context, "app.Station")

        expect:
        weather instanceof InterceptedProxy
        weather.latest() == "traced forecast 1"
        station.report() == "traced forecast 1"
        weather.toString() == "weather of forecast 1"
        getBean(context, "app.Inheriting").toString() == "inherited"
        getBean(context, "app.Plain").toString().startsWith("app.Plain@")

        when:
        context.publishEvent(new RefreshEvent())

        then:
        recorded() == ["closed forecast 1"]
        weather.latest() == "traced forecast 2"
        station.report() == "traced forecast 2"
        weather.toString() == "weather of forecast 2"

        cleanup:
        context.close()
    }

    void "a bean of each thread"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@ThreadLocal
@OneObject
export class PerThread {
    private readonly id: int;

    constructor(recorder: Recorder) {
        this.id = recorder.next();
    }

    number(): int {
        return this.id;
    }
}

@Singleton
export class Using {
    constructor(private readonly bean: PerThread) {
    }

    number(): int {
        return this.bean.number();
    }
}
''', SERVER, true)
        def bean = getBean(context, "app.PerThread")
        def using = getBean(context, "app.Using")
        def loops = eventLoops(context).loops()

        expect: "each thread that calls it from Java has its own"
        bean instanceof InterceptedProxy
        bean.number() == bean.number()
        CompletableFuture.supplyAsync { bean.number() }.get(5, TimeUnit.SECONDS) != bean.number()

        and: "and an event loop is a thread"
        List<Integer> numbers = loops.collect { loop -> loop.submit { using.number() }.get(5, TimeUnit.SECONDS) }
        numbers.toSet().size() == loops.size()
        loops.collect { loop -> loop.submit { using.number() }.get(5, TimeUnit.SECONDS) } == numbers

        cleanup:
        context.close()
    }

    void "a bean of each request, which is destroyed when the request is terminated"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@RequestScope
@OneObject
export class PerRequest {
    private readonly id: int;

    constructor(private readonly recorder: Recorder) {
        this.id = recorder.next();
    }

    number(): int {
        return this.id;
    }

    @PreDestroy
    close(): void {
        this.recorder.record("closed " + this.id);
    }
}

@Singleton
export class Using {
    constructor(private readonly bean: PerRequest) {
    }

    number(): int {
        return this.bean.number();
    }
}
''', SERVER, true)
        def bean = getBean(context, "app.PerRequest")
        def using = getBean(context, "app.Using")
        def loop = eventLoops(context).loops()[0]
        Closure<List<Integer>> request = {
            def made = new SimpleHttpRequest(io.micronaut.http.HttpMethod.GET, "/", null)
            List<Integer> numbers = loop.submit {
                ServerRequestContext.with(made, { [bean.number(), using.number(), using.number()] } as java.util.function.Supplier)
            }.get(5, TimeUnit.SECONDS)
            context.publishEvent(new HttpRequestTerminatedEvent(made))
            return numbers
        }

        expect:
        bean instanceof InterceptedProxy
        request() == [1, 1, 1]
        request() == [2, 2, 2]
        recorded() == ["closed 1", "closed 2"]

        cleanup:
        context.close()
    }

    void "a bean of a scope written in Java, made by a prototype factory, and two that need each other: #what"() {
        given:
        java(SCOPE, KEPT.replace("@PROXY@", proxy))
        customizer = new BeanResolutionCustomizer() {
            @Override
            boolean shouldInitializeBean(BeanResolutionContext resolutionContext, BeanDefinition<?> definition, Object bean) {
                return !(definition.proxy && definition.annotationMetadata.hasStereotype("scopes.Kept"))
            }

            @Override
            boolean shouldPreserveLazyProxyTargetResolutionPath(BeanResolutionContext resolutionContext, BeanDefinition<?> definition) {
                return !definition.annotationMetadata.hasStereotype("scopes.Kept")
            }

            @Override
            Optional<?> resolveNullBean(Argument<?> requested, Argument<?> resolved, BeanDefinition<?> definition) {
                return Optional.empty()
            }
        }
        ApplicationContext context = buildContext(IMPORTS + """
import { Kept } from "java:scopes";

export class Produced {
    ping(): string {
        return "ok";
    }
}

@Factory
@Prototype
export class ProducingFactory {
    @Bean
    @Kept
    produce(): Produced {
        return new Produced();
    }
}
${proxy ? CIRCULAR : ''}
""")
        def scope = context.getBean(context.classLoader.loadClass("scopes.KeptCustomScope"))

        expect:
        context.getBean(type(context, "Produced")).ping() == "ok"
        context.getBean(type(context, "Produced")).ping() == "ok"
        scope.maxDepth == 1

        and:
        !proxy || context.getBean(type(context, "Pig")).nameOfFood() == "food"
        !proxy || context.getBean(type(context, "Food")).nameOfPig() == "pig"

        cleanup:
        context.close()

        where:
        what                   | proxy
        "without a proxy"      | ""
        "behind a lazy proxy"  | "@ScopedProxy @Around(proxyTarget = true, lazy = true)"
    }

    private static final String CIRCULAR = '''
@Kept
export class Pig {
    @Inject
    private food!: Food;

    name(): string {
        return "pig";
    }

    nameOfFood(): string {
        return this.food.name();
    }
}

@Kept
export class Food {
    @Inject
    private pig!: Pig;

    name(): string {
        return "food";
    }

    nameOfPig(): string {
        return this.pig.name();
    }
}
'''

    void "a lazy proxy of what a factory made as null is the one the context is customized to resolve"() {
        given:
        customizer = new BeanResolutionCustomizer() {
            @Override
            Optional<?> resolveNullBean(Argument<?> requested, Argument<?> resolved, BeanDefinition<?> definition) {
                return definition.beanType.name == "substitute.Product" ? Optional.of(definition.beanType.getDeclaredConstructor().newInstance()) : Optional.empty()
            }
        }
        java('''
package substitute;

public class Product {
    public String name() {
        return "substitute";
    }
}
''')
        ApplicationContext context = buildContext(IMPORTS + '''
import { Product } from "java:substitute";

export const LazilyProxied = annotation(Around({ proxyTarget: true, lazy: true }));

@Singleton
@InterceptorBean(LazilyProxied)
export class LazyInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

@Factory
export class ProductFactory {
    @LazilyProxied
    @Prototype
    product(): Product | null {
        return null;
    }
}
''')
        Class<?> product = context.classLoader.loadClass("substitute.Product")

        expect:
        context.getBean(product).class != product
        context.getBean(product).name() == "substitute"
        context.getProxyTargetBean(product, null).name() == "substitute"

        cleanup:
        context.close()
    }
}
