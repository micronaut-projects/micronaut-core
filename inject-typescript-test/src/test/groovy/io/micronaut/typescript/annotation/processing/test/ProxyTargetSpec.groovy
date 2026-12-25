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
import io.micronaut.context.BeanResolutionCustomizer
import io.micronaut.core.type.Argument
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ProxyBeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.runtime.context.scope.refresh.RefreshEvent
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder


/**
 * A TypeScript bean behind a proxy that is a Java object of its own, as advice that asks for a proxy of a target has it.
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

    private static final String SHOUTING = IMPORTS + '''
import { Named } from "java:jakarta.inject";

export const Shouting = annotation(Around({ proxyTarget: true }));

@Singleton
@InterceptorBean(Shouting)
export class ShoutingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return ("" + context.proceed()).toUpperCase();
    }
}

export interface Greeter {
    greet(name: string): string;
}
'''

    void "a proxy of a target that is exposed as its interface alone is created, and is found from the definition of the target"() {
        given:
        ApplicationContext context = buildContext(SHOUTING + '''
@Singleton
@Bean({ typed: Greeter })
@Shouting
export class DefaultGreeter implements Greeter {
    greet(name: string): string {
        return "hello " + name;
    }
}
''')
        Class<?> greeter = type(context, "Greeter")
        BeanDefinition proxy = context.getBeanDefinition(greeter)
        BeanDefinition target = context.findProxyTargetBeanDefinition(proxy).get()

        expect:
        proxy instanceof ProxyBeanDefinition
        target.exposedTypes == [greeter] as Set
        context.findProxyBeanDefinition(target).get().is(proxy)

        and:
        context.getBean(greeter).greet("world") == "HELLO WORLD"
        context.getBeansOfType(type(context, "DefaultGreeter")).isEmpty()

        cleanup:
        context.close()
    }

    void "proxies of qualified targets that are exposed as their interface alone are created"() {
        given:
        ApplicationContext context = buildContext(SHOUTING + '''
@Singleton
@Named("english")
@Bean({ typed: Greeter })
@Shouting
export class EnglishGreeter implements Greeter {
    greet(name: string): string {
        return "hello " + name;
    }
}

@Singleton
@Named("french")
@Bean({ typed: Greeter })
@Shouting
export class FrenchGreeter implements Greeter {
    greet(name: string): string {
        return "bonjour " + name;
    }
}
''')
        Class<?> greeter = type(context, "Greeter")

        expect:
        context.getBean(greeter, Qualifiers.byName("english")).greet("world") == "HELLO WORLD"
        context.getBean(greeter, Qualifiers.byName("french")).greet("world") == "BONJOUR WORLD"
        context.getBeansOfType(greeter)*.greet("world") as Set == ["HELLO WORLD", "BONJOUR WORLD"] as Set

        cleanup:
        context.close()
    }

    void "proxies of targets of one class that are exposed as their interfaces alone are told apart by their type arguments"() {
        given:
        ApplicationContext context = buildContext(SHOUTING + '''
export interface Counter {
    count(): string;
}

export class Box<T> implements Greeter, Counter {
    value: T | null = null;

    greet(name: string): string {
        return "hello " + name + " from " + this.value;
    }

    count(): string {
        return "count " + this.value;
    }
}

@Factory
export class BoxFactory {
    @Singleton
    @Bean({ typed: Greeter })
    @Shouting
    stringBox(): Box<string> {
        const box = new Box<string>();
        box.value = "text";
        return box;
    }

    @Singleton
    @Bean({ typed: Counter })
    @Shouting
    integerBox(): Box<int> {
        const box = new Box<int>();
        box.value = 42;
        return box;
    }
}
''')

        expect:
        context.getBean(type(context, "Greeter")).greet("world") == "HELLO WORLD FROM TEXT"
        context.getBean(type(context, "Counter")).count() == "COUNT 42"

        cleanup:
        context.close()
    }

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
