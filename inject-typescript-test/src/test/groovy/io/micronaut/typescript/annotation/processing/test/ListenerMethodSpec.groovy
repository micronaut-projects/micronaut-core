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
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.event.ShutdownEvent
import io.micronaut.context.event.StartupEvent
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.DisposableBeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

/**
 * Methods the framework calls: listeners of events, listeners of messages, and what runs as a bean is created and destroyed.
 */
class ListenerMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String ADVICE = '''
import { Around, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable, Factory, Requires } from "java:io.micronaut.context.annotation";
import { ApplicationEventListener, ShutdownEvent, StartupEvent } from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Introspected } from "java:io.micronaut.core.annotation";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Async } from "java:io.micronaut.scheduling.annotation";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const Logged = annotation(Around);

@InterceptorBean(Logged)
@Singleton
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(`around ${context.getMethodName()}`);
        return context.proceed();
    }
}
'''

    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder)
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.substring(0, it.indexOf(" on ")) }
    }

    void "listeners of events: by annotation and by interface, with advice, for data of TypeScript, and where they are required"() {
        given:
        ApplicationContext context = buildContext(ADVICE + '''
@Introspected
export class SampleEvent {
    constructor(readonly message: string = "Something happened") {
    }
}

@Requires({ property: "feature.enabled", value: "true" })
@Singleton
export class Listeners {
    constructor(private readonly recorder: Recorder) {
    }

    @Logged
    @EventListener
    started(event: StartupEvent): void {
        this.recorder.record("started");
    }

    @EventListener
    stopped(event: ShutdownEvent): void {
        this.recorder.record("stopped");
    }

    @EventListener
    sample(event: SampleEvent): void {
        this.recorder.record(`sample ${event instanceof SampleEvent} ${event.message}`);
    }

    @EventListener
    @Async
    later(event: SampleEvent): void {
        this.recorder.record(`later ${event.message}`);
    }
}

@Singleton
export class ByInterface implements ApplicationEventListener.Required<StartupEvent> {
    constructor(private readonly recorder: Recorder) {
    }

    onApplicationEvent(event: StartupEvent): void {
        this.recorder.record("by interface");
    }
}

@Requires({ property: "not.present" })
@Singleton
export class Disabled {
    constructor(private readonly recorder: Recorder) {
    }

    @EventListener
    sample(event: SampleEvent): void {
        this.recorder.record("disabled");
    }
}
''', ["feature.enabled": "true", "micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        def definition = context.getBeanDefinitions(ApplicationEventListener).find {
            it.stringValue(Requires, "property").orElse(null) == "feature.enabled" && it.getTypeArguments(ApplicationEventListener)[0].type == StartupEvent
        }
        Class<?> sample = context.classLoader.loadClass("app.SampleEvent")

        expect:
        recorded().containsAll(["around started", "started", "by interface"])
        definition != null
        definition.stringValue(Requires, "value").get() == "true"
        !context.containsBean(context.classLoader.loadClass("app.Disabled"))
        context.getBeansOfType(ApplicationEventListener, Qualifiers.byTypeArguments(sample)).size() == 2

        when:
        context.publishEvent(sample.getConstructor(String).newInstance("test"))
        context.publishEvent(new StartupEvent(context))

        then:
        recorded().contains("sample true test")
        recorded().count("by interface") == 2
        recorded().count("around started") == 2
        new PollingConditions(timeout: 5).eventually {
            assert recorded().contains("later test")
        }
        !recorded().contains("disabled")

        when:
        context.publishEvent(new ShutdownEvent(context))

        then:
        recorded().contains("stopped")

        cleanup:
        context.close()
    }

    void "a method whose annotation is a stereotype of a bean is executable, and no factory method, outside a factory"() {
        given:
        java('''
package messages;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Executable;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Bean
@Executable(processOnStartup = true)
public @interface MessageListener {
    String queue() default "";
}
''', '''
package messages;

import io.micronaut.context.annotation.AliasFor;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@MessageListener
public @interface TestConsumer {
    String topic() default "";

    @AliasFor(annotation = MessageListener.class, member = "queue")
    String queue() default "";
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { MessageListener, TestConsumer } from "java:messages";
import type { int } from "micronaut";
import { OneObject } from "java:io.micronaut.context.typescript";

@Singleton
@OneObject
export class OrderConsumer {
    private received: string[] = [];

    @TestConsumer({ topic: "orders", queue: "order-queue" })
    onOrder(message: string): int {
        this.received.push(message);
        return this.received.length;
    }

    @TestConsumer({ topic: "messages" })
    onMessage(message: string): void {
        this.received.push(message);
    }
}

@MessageListener
export class ProductListener {
    @TestConsumer({ topic: "product" })
    receive(data: string): void {
    }
}
''')
        def definition = getBeanDefinition(context, "app.OrderConsumer")
        def onOrder = definition.findMethod("onOrder", String).get()
        def consumer = getBean(context, "app.OrderConsumer")

        expect:
        definition.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        !definition.hasStereotype(Factory)
        definition.executableMethods.size() == 2
        onOrder.hasDeclaredAnnotation("messages.TestConsumer")
        onOrder.stringValue("messages.TestConsumer", "topic").get() == "orders"
        onOrder.stringValue("messages.MessageListener", "queue").get() == "order-queue"
        onOrder.hasStereotype(io.micronaut.context.annotation.Bean)
        onOrder.booleanValue(io.micronaut.context.annotation.Executable, "processOnStartup").get()
        definition.executableMethodsForProcessing.size() == 2
        definition.findMethod("onMessage", String).get().returnType.type == void
        consumer.onOrder("first") == 1
        consumer.onOrder("second") == 2
        getBeanDefinition(context, "app.ProductListener").findMethod("receive", String).get().stringValue("messages.TestConsumer", "topic").get() == "product"

        cleanup:
        context.close()
    }

    void "a factory has the methods of the class it extends, also the one that destroys what they make"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class Bar {
    constructor(private readonly recorder: Recorder) {
    }

    name(): string {
        return "inherited";
    }

    close(): void {
        this.recorder.record("closed");
    }
}

export class BaseFactory {
    constructor(protected readonly recorder: Recorder) {
    }

    @Bean({ preDestroy: "close" })
    @Singleton
    bar(): Bar {
        return new Bar(this.recorder);
    }
}

@Factory
export class BarFactory extends BaseFactory {
}
''')
        def bar = getBean(context, "app.Bar")

        expect:
        bar.name() == "inherited"
        context.classLoader.loadClass("app.BarFactory").getMethod("bar").declaringClass == context.classLoader.loadClass("app.BaseFactory")

        when:
        context.destroyBean(bar)

        then:
        recorded().contains("closed")

        cleanup:
        context.close()
    }

    void "what runs after injection and before destruction, of beans, of beans with advice and of beans that depend on each other"() {
        given:
        String source = ADVICE + '''
@Singleton
@OneObject
export class Dependency {
    constructor(private readonly recorder: Recorder) {
    }

    @PostConstruct
    init(): void {
        this.recorder.record("dependency init");
    }

    @PreDestroy
    destroy(): void {
        this.recorder.record("dependency destroy");
    }

    name(): string {
        return "dependency";
    }
}

@Singleton
@OneObject
export class Main {
    @Inject
    private dependency!: Dependency;

    constructor(private readonly recorder: Recorder) {
    }

    @PostConstruct
    init(): void {
        this.recorder.record(`main init with ${this.dependency.name()}`);
    }

    @PreDestroy
    destroy(): void {
        this.recorder.record("main destroy");
    }
}

@Logged
@Singleton
@OneObject
export class ClassAdvised {
    constructor(private readonly recorder: Recorder) {
    }

    some(): string {
        return "good";
    }

    @PostConstruct
    created(): void {
        this.recorder.record("class advised created");
    }

    @PreDestroy
    destroyed(): void {
        this.recorder.record("class advised destroyed");
    }
}

@Singleton
@OneObject
export class MethodAdvised {
    constructor(private readonly recorder: Recorder) {
    }

    @Logged
    some(): string {
        return "good";
    }

    @PostConstruct
    created(): void {
        this.recorder.record("method advised created");
    }

    @PreDestroy
    destroyed(): void {
        this.recorder.record("method advised destroyed");
    }
}

export class NoBean {
    @PostConstruct
    init(): void {
    }
}
'''
        ApplicationContext context = buildContext(source)
        def main = getBean(context, "app.Main")
        def classAdvised = getBean(context, "app.ClassAdvised")
        def methodAdvised = getBean(context, "app.MethodAdvised")
        def definition = buildBeanDefinition("app", "Main", source)

        expect: "a method that runs after injection alone makes no bean"
        buildBeanDefinition("app", "NoBean", source) == null
        definition.postConstructMethods.size() == 1
        definition.preDestroyMethods.size() == 1
        definition instanceof DisposableBeanDefinition
        recorded().findAll { it.contains("init") } == ["dependency init", "main init with dependency"]
        classAdvised.some() == "good"
        methodAdvised.some() == "good"
        recorded().count("around some") == 2
        recorded().count("class advised created") == 1
        recorded().count("method advised created") == 1

        when:
        context.destroyBean(main)
        [classAdvised, methodAdvised].each { context.destroyBean(it) }

        then:
        recorded().containsAll(["main destroy", "class advised destroyed", "method advised destroyed"])
        !recorded().contains("dependency destroy")

        when:
        context.close()

        then:
        recorded().count("dependency destroy") == 1
        recorded().count("main destroy") == 1
    }

    void "interceptors that run around what runs after injection and before destruction"() {
        given:
        ApplicationContext context = buildContext(ADVICE + '''
@InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT })
@InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY })
class LifecycleMembers {
}
export const Lifecycle = annotation(LifecycleMembers);

@InterceptorBinding({ value: Lifecycle, kind: InterceptorKind.POST_CONSTRUCT })
@Singleton
export class PostConstructInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("post construct");
        return context.proceed();
    }
}

@InterceptorBinding({ value: Lifecycle, kind: InterceptorKind.PRE_DESTROY })
@Singleton
export class PreDestroyInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("pre destroy");
        return context.proceed();
    }
}

@Lifecycle
@Singleton
export class Service {
    @PostConstruct
    init(): void {
    }

    call(): string {
        return "ok";
    }
}

@Lifecycle
@Logged
@Singleton
export class AdvisedService {
    @PostConstruct
    init(): void {
    }

    call(): string {
        return "ok";
    }
}

export class Product {
    call(): string {
        return "product";
    }
}

@Factory
export class Products {
    @Lifecycle
    @Singleton
    product(): Product {
        return new Product();
    }
}
''')

        when:
        def service = getBean(context, "app.Service")
        def advised = getBean(context, "app.AdvisedService")
        def product = getBean(context, "app.Product")

        then:
        service.call() == "ok"
        advised.call() == "ok"
        product.call() == "product"
        recorded().count("post construct") == 3
        recorded().count("around call") == 1
        !recorded().contains("pre destroy")

        when:
        [service, advised].each { context.destroyBean(it) }

        then:
        recorded().count("pre destroy") == 2

        cleanup:
        context.close()
    }
}
