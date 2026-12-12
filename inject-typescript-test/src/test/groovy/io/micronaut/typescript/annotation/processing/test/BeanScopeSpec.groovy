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
import io.micronaut.context.annotation.DefaultScope
import io.micronaut.context.annotation.Prototype
import io.micronaut.core.type.Argument
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.http.context.event.HttpRequestTerminatedEvent
import io.micronaut.http.simple.SimpleHttpRequest
import io.micronaut.inject.BeanDefinition
import io.micronaut.runtime.context.scope.refresh.RefreshEvent
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The scopes of a TypeScript bean: those that put a proxy in front of it, one written in Java, and the default one of an
 * annotation.
 */
class BeanScopeSpec extends AbstractTypeScriptTypeElementSpec {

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

        and: "the object is told that its bean is destroyed by a task of its loop, once the scope has let go of it"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert recorded() == ["closed 1", "closed 2"]
        }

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

    private static final String SOME_ANNOTATION = IMPORTS + '''
import { DefaultScope } from "java:io.micronaut.context.annotation";

export const SomeAnn = annotation(DefaultScope(Singleton));

export class MyBean {
}
'''

    void "the default scope of an annotation is that of a class without another"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("test", SOME_ANNOTATION + '''
@SomeAnn
export class Defaulted {
}

@SomeAnn
@Prototype
export class Overridden {
}

@Factory
@Prototype
export class MyBeanFactory {
}

@Factory
export class OtherFactory {
    @SomeAnn
    @Prototype
    prototype(): MyBean {
        return new MyBean();
    }

    @SomeAnn
    @Bean
    one(): MyBean {
        return new MyBean();
    }

    @Bean
    bean(): MyBean {
        return new MyBean();
    }
}
''')
        Closure<BeanDefinition> of = { String name -> definitions['$' + name + '$Definition'] }
        List<BeanDefinition> made = definitions.findAll { it.value.beanType.simpleName == "MyBean" }.values().sort { it.beanDefinitionName }

        expect:
        of("Defaulted").singleton
        of("Defaulted").hasDeclaredStereotype("jakarta.inject.Singleton")
        of("Defaulted").hasStereotype(DefaultScope)
        !of("Overridden").singleton
        !of("Overridden").hasDeclaredStereotype("jakarta.inject.Singleton")
        of("Overridden").hasDeclaredStereotype(Prototype)
        !of("MyBeanFactory").singleton
        of("MyBeanFactory").scopeName.get() == Prototype.NAME

        and: "of what a factory makes too"
        made.size() == 3
        made.count { it.singleton } == 1
        made.find { it.singleton }.hasStereotype("test.SomeAnn")
        made.findAll { !it.singleton }.every { !it.hasDeclaredStereotype("jakarta.inject.Singleton") }
    }
}
