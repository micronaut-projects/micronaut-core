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

import io.micronaut.aop.Adapter
import io.micronaut.aop.InterceptorBinding
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.event.StartupEvent
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.AdvisedBeanType
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets

/**
 * The beans that stand for one method of a TypeScript class: an event listener, and what an annotation with
 * {@code @Adapter} makes of a method.
 */
class AdapterSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String PARSER = '''
import { Adapter } from "java:io.micronaut.aop";
import { Requires } from "java:io.micronaut.context.annotation";
import { Indexed } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { bytes } from "micronaut";

export interface Parser {
    parse(value: bytes): string;
}

@Adapter(Parser)
class ParseMembers {
}
export const Parse = annotation(ParseMembers);
'''

    private static BeanDefinition adapter(Map<String, BeanDefinition> definitions, String name) {
        return definitions.find { it.key.contains(name) }?.value
    }

    private static List<String> events(Recorder recorder) {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    void "an adapter of a method of a bean whose requirements fail is not there"() {
        given:
        ApplicationContext context = buildContext(PARSER + '''
@Singleton
@Requires({ property: "not.present" })
export class AsciiParser {
    @Parse
    parseAsAscii(value: bytes): string {
        return String.fromCharCode(...value);
    }
}
''')
        Class<?> adapted = context.classLoader.loadClass("app.Parser")

        expect:
        !context.containsBean(adapted)
        context.getBeansOfType(adapted).isEmpty()

        cleanup:
        context.close()
    }

    void "an adapter calls the method, with an array of bytes"() {
        given:
        ApplicationContext context = buildContext(PARSER + '''
@Singleton
export class AsciiParser {
    @Parse
    parseAsAscii(value: bytes): string {
        return String.fromCharCode(...Array.from(value));
    }
}

@Singleton
export class Reader {
    constructor(private readonly parser: Parser) {
    }

    read(value: bytes): string {
        return "read " + this.parser.parse(value);
    }
}
''')
        Class<?> adapted = context.classLoader.loadClass("app.Parser")
        byte[] bytes = "test".getBytes(StandardCharsets.US_ASCII)

        expect:
        context.getBean(adapted).parse(bytes) == "test"
        (context.getBeanDefinition(adapted) as BeanDefinitionReference<?>).indexes as List == [adapted]
        context.getBeanDefinition(adapted).hasAnnotation("jakarta.inject.Singleton")

        and: "a TypeScript class is given the adapter for the interface it implements"
        getBean(context, "app.Reader").read(bytes) == "read test"

        cleanup:
        context.close()
    }

    void "an adapter has the annotations of its bean and the type arguments of the interface it implements"() {
        when:
        BeanDefinition definition = adapter(buildBeanDefinitions("test", '''
import { Adapter } from "java:io.micronaut.aop";
import { Requires } from "java:io.micronaut.context.annotation";
import { ApplicationEventListener, StartupEvent } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";

@Singleton
@Requires({ property: "foo.bar" })
export class Test {
    @Adapter(ApplicationEventListener)
    onStartup(event: StartupEvent): void {
    }
}
'''), 'ApplicationEventListener$onStartup')

        then:
        definition.hasAnnotation(Requires)
        definition.stringValue(Requires, "property").get() == "foo.bar"
        !(definition instanceof AdvisedBeanType)
        ApplicationEventListener.isAssignableFrom(definition.beanType)
        definition.getTypeArguments(ApplicationEventListener)*.type == [StartupEvent]
    }

    void "a method that implements a Java method with an adapter has the adapter"() {
        given:
        java('''
package contract;

import io.micronaut.aop.Adapter;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;

public interface StartupContract {
    @Adapter(ApplicationEventListener.class)
    void onStartup(StartupEvent event);
}
''')

        when:
        BeanDefinition definition = adapter(buildBeanDefinitions("test", '''
import type { StartupEvent } from "java:io.micronaut.context.event";
import { StartupContract } from "java:contract";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test implements StartupContract {
    onStartup(event: StartupEvent): void {
    }
}
'''), 'ApplicationEventListener$onStartup')

        then:
        ApplicationEventListener.isAssignableFrom(definition.beanType)
        definition.getTypeArguments(ApplicationEventListener)*.type == [StartupEvent]
    }

    void "an adapter honours the bound of a type parameter of its interface, and the order of the arguments"() {
        given:
        java('''
package adapted;

import java.util.function.Consumer;

public interface Foo<T extends CharSequence> extends Consumer<T> {
}
''', '''
package adapted;

public interface TwoArguments<M, E> {
    void onEvent(M metadata, E event);
}
''')

        when:
        String imports = '''
import { Adapter } from "java:io.micronaut.aop";
import { ApplicationEventListener, StartupEvent } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { Foo, TwoArguments } from "java:adapted";
import type { int } from "micronaut";

'''
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("test", imports + '''
@Singleton
export class Test {
    @Adapter(Foo)
    myMethod(blah: string): void {
    }

    @Adapter(TwoArguments)
    onBoth(count: Test, event: StartupEvent): void {
    }
}
''')
        BeanDefinition foo = adapter(definitions, 'Foo$myMethod')
        BeanDefinition both = adapter(definitions, 'TwoArguments$onBoth')

        then:
        foo.getTypeArguments("adapted.Foo")*.type == [String]
        both.getTypeArguments("adapted.TwoArguments")*.type*.name == ["test.Test", StartupEvent.name]

        and: "a type outside the bound is an error"
        buildErrors("test", imports + '''
@Singleton
export class Test {
    @Adapter(Foo)
    myMethod(blah: int | null): void {
    }
}
''').any { it.contains("Cannot adapt method [myMethod] to target method [accept(T)]. Type [java.lang.Integer] is not a subtype of type [java.lang.CharSequence] for argument at position 0") }

        and: "and so is an argument too many"
        buildErrors("test", imports + '''
@Singleton
export class Test {
    @Adapter(ApplicationEventListener)
    onStartup(event: StartupEvent, stuff: boolean): void {
    }
}
''').any { it.contains("Cannot adapt method [onStartup] to target method [onApplicationEvent(E)]. Argument lengths don't match.") }
    }

    void "an event listener that is async, and one with advice whose interceptor is told which method it runs around"() {
        given:
        ApplicationContext context = buildContext('''
import { Adapter, Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { ApplicationEventListener, ApplicationEventPublisher } from "java:io.micronaut.context.event";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Indexed } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const TransactionalEventAdvice = annotation(Around);
export const TransactionalEventListener = annotation(Adapter(ApplicationEventListener), Indexed(ApplicationEventListener), TransactionalEventAdvice);

@Singleton
@InterceptorBean(TransactionalEventAdvice)
export class TransactionalEventInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("advice of " + context.getExecutableMethod().getMethodName());
        return context.proceed();
    }
}

export class TheEvent {
    constructor(readonly name: string) {
    }
}

@Singleton
export class MyBean {
    @Inject
    private recorder!: Recorder;

    constructor(private readonly publisher: ApplicationEventPublisher<TheEvent>) {
    }

    triggerEvent(): void {
        this.publisher.publishEvent(new TheEvent("it"));
    }

    @TransactionalEventListener
    test(event: TheEvent): void {
        this.recorder.record("event " + event.name);
    }

    @EventListener
    async later(event: TheEvent): Promise<void> {
        await Promise.resolve();
        this.recorder.record("later " + event.name);
    }
}
''')
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        getBean(context, "app.MyBean").triggerEvent()
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().size() == 3
        }

        then:
        events(recorder).findAll { it != "later it" } == ["advice of test", "event it"]
        events(recorder).contains("later it")

        cleanup:
        context.close()
    }

    void "class level advice of the bean is not copied to the adapter, which keeps that of the adapted interface"() {
        given:
        java('''
package advice;

import io.micronaut.aop.Around;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Around
public @interface Traced {
}
''', '''
package advice;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Traced
public @interface Composed {
}
''', '''
package advice;

@Traced
public interface TracedListener {
    void handle(String event);
}
''', '''
package advice;

@Composed
public interface ComposedListener {
    void handle(String event);
}
''')
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("test", '''
import { Adapter, Around, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import { Indexed } from "java:io.micronaut.core.annotation";
import { StartupEvent } from "java:io.micronaut.context.event";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Singleton } from "java:jakarta.inject";
import { ComposedListener, Traced, TracedListener } from "java:advice";
import { annotation } from "micronaut";

export const Logged = annotation(Around);
export const Timed = annotation(Around);
export const Tracked = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND }), InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }));
export const TracedListenerMethod = annotation(Adapter(TracedListener), Indexed(TracedListener));
export const ComposedListenerMethod = annotation(Adapter(ComposedListener), Indexed(ComposedListener));

@Singleton
@Logged
export class LoggedBean {
    @EventListener
    onEvent(event: StartupEvent): void {
    }

    @TracedListenerMethod
    onTraced(event: string): void {
    }
}

@Singleton
@Traced
@Timed
export class SharingBean {
    @ComposedListenerMethod
    onComposed(event: string): void {
    }
}

@Singleton
@Tracked
export class TrackedBean {
    @EventListener
    onEvent(event: StartupEvent): void {
    }
}
''')
        BeanDefinition plain = adapter(definitions, 'LoggedBean$ApplicationEventListener$onEvent')
        BeanDefinition traced = adapter(definitions, 'LoggedBean$TracedListener$onTraced')
        BeanDefinition composed = adapter(definitions, 'SharingBean$ComposedListener$onComposed')
        BeanDefinition tracked = adapter(definitions, 'TrackedBean$ApplicationEventListener$onEvent')

        expect:
        !plain.hasAnnotation("test.Logged")
        !plain.hasStereotype(AnnotationUtil.ANN_AROUND)
        plain.getAnnotationValuesByType(InterceptorBinding).isEmpty()
        plain.getAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS) == null

        and: "only the advice of the interface remains"
        traced.hasAnnotation("advice.Traced")
        !traced.hasAnnotation("test.Logged")
        traced.getAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS) != null
        traced.getAnnotationValuesByType(InterceptorBinding)*.stringValue()*.orElse(null) == ["advice.Traced"]

        and: "also where it is composed and the class shares it"
        composed.hasAnnotation("advice.Composed")
        composed.hasStereotype("advice.Traced")
        composed.hasStereotype(AnnotationUtil.ANN_AROUND)
        composed.getAnnotationValuesByType(InterceptorBinding)*.stringValue()*.orElse(null) == ["advice.Traced"]
        !composed.hasAnnotation("test.Timed")

        and: "repeated bindings are not copied either"
        !tracked.hasAnnotation("test.Tracked")
        !tracked.hasStereotype("test.Tracked")
        tracked.getAnnotationValuesByType(InterceptorBinding).isEmpty()
        tracked.getAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS) == null
    }

    void "class level advice with repeated bindings runs for the bean and not for its event listener"() {
        given:
        ApplicationContext context = buildContext('''
import { InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const Tracked = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND }), InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }));

@Prototype
@OneObject
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.AROUND })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.POST_CONSTRUCT })
export class TrackingInterceptor implements MethodInterceptor.Required<any, any> {
    private readonly id: number;

    constructor(private readonly recorder: Recorder) {
        this.id = recorder.next();
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(`${this.id}:${context.getKind().name()}:${context.getMethodName()}`);
        return context.proceed();
    }
}

export class TheEvent {
    constructor(readonly name: string) {
    }
}

@Singleton
@OneObject
@Tracked
export class TrackedBean {
    @Inject
    private recorder!: Recorder;

    @PostConstruct
    init(): void {
    }

    @EventListener
    onEvent(event: TheEvent): void {
        this.recorder.record("received");
    }
}
''')
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        Class<?> beanType = context.classLoader.loadClass("app.TrackedBean")

        when:
        context.getBean(beanType)
        def adapter = context.getBeanDefinitions(ApplicationEventListener)
            .find { it.stringValue(Adapter, "adaptedBean").orElse(null) == beanType.name }
        context.getBean(adapter)

        then:
        !adapter.hasAnnotation("app.Tracked")
        adapter.getAnnotationValuesByType(InterceptorBinding).isEmpty()
        events(recorder) == ["1:POST_CONSTRUCT:init"]

        when:
        context.publishEvent(context.classLoader.loadClass("app.TheEvent").newInstance("it"))

        then:
        events(recorder) == ["1:POST_CONSTRUCT:init", "1:AROUND:onEvent", "received"]

        cleanup:
        context.close()
    }
}
