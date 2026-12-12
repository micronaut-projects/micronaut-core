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
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * What runs when a TypeScript bean is destroyed.
 */
class DestructionSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { BeanContext, BeanRegistration } from "java:io.micronaut.context";
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { BeanDestroyedEventListener, BeanPreDestroyEventListener } from "java:io.micronaut.context.event";
import type { BeanDestroyedEvent, BeanPreDestroyEvent } from "java:io.micronaut.context.event";
import { OneObject } from "java:io.micronaut.context.typescript";
import { PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ExecutorService, Executors } from "java:java.util.concurrent";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";
'''

    private static final String TRACED = '''
export const Traced = annotation(Around);

@Singleton
@InterceptorBean(Traced)
export class TracingInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getKind().name() + ":" + context.getMethodName());
        return context.proceed();
    }
}
'''

    private static final String TRACED_LIFECYCLE = '''
export const Traced = annotation(Around, InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY }));

@Singleton
@InterceptorBinding({ value: Traced, kind: InterceptorKind.AROUND })
@InterceptorBinding({ value: Traced, kind: InterceptorKind.PRE_DESTROY })
export class TracingInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getKind().name() + ":" + context.getMethodName());
        return context.proceed();
    }
}
'''

    private static final String CLOSE = 'close(): void { this.recorder.record("close"); }'
    private static final String CLOSE_LATER = 'async close(): Promise<void> { await new Promise<void>(resolve => setTimeout(resolve, 20)); this.recorder.record("close"); }'
    private static final String MADE = '@Factory export class Makers { constructor(private readonly recorder: Recorder) {} @Singleton @Bean({ preDestroy: "close" }) my(): My { return new My(this.recorder); } }'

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

    void "a class names the method that runs before it is destroyed: #what"() {
        given:
        ApplicationContext context = contextOf("""
export class AbstractTest {
    @Inject
    protected recorder!: Recorder;

    $inherited
}

$TRACED

@Singleton
@OneObject
@Bean({ preDestroy: "close" })
$advice
export class Test extends AbstractTest {
    $own

    doStuff(): void {
    }
}
""")
        def bean = context.getBean(type(context, "Test"))

        when:
        bean.doStuff()
        context.destroyBean(type(context, "Test"))

        then: "it ran once, and no advice ran around it"
        recorded() == (advice ? ["AROUND:doStuff"] : []) + ["close"]
        !bean.is(context.getBean(type(context, "Test")))

        when:
        context.stop()

        then: "and for the bean that was created since, when the context closed"
        recorded().count("close") == 2

        cleanup:
        context?.close()

        where:
        what                            | inherited                                         | own                                                           | advice
        "its own"                       | ""                                                | 'close(): void { this.recorder.record("close"); }'            | ""
        "one of the class it extends"   | 'close(): void { this.recorder.record("close"); }' | ""                                                            | ""
        "one marked to run as well"     | ""                                                | '@PreDestroy close(): void { this.recorder.record("close"); }' | ""
        "one of a class with advice"    | ""                                                | 'close(): void { this.recorder.record("close"); }'            | "@Traced"
        "an async one"                  | ""                                                | 'async close(): Promise<void> { await Promise.resolve(); this.recorder.record("close"); }' | ""
    }

    void "every object of a bean is told that it ends, and what it awaits is waited for: #what"() {
        given:
        ApplicationContext context = contextOf("""
$source
""")
        def bean = context.getBean(type(context, "My"))
        eventLoops(context).loops().each { loop -> loop.submit { bean.use() }.get(5, TimeUnit.SECONDS) }

        when:
        context.close()

        then:
        recorded() == ["close", "close"]
        recorder.recorded().toSet().size() == 2

        where:
        what                          | source
        "PreDestroy"                  | "@Singleton export class My { @Inject private recorder!: Recorder; use(): void {} @PreDestroy $CLOSE }"
        "an async PreDestroy"         | "@Singleton export class My { @Inject private recorder!: Recorder; use(): void {} @PreDestroy $CLOSE_LATER }"
        "a method the class names"    | "@Singleton @Bean({ preDestroy: 'close' }) export class My { @Inject private recorder!: Recorder; use(): void {} $CLOSE }"
        "an async one"                | "@Singleton @Bean({ preDestroy: 'close' }) export class My { @Inject private recorder!: Recorder; use(): void {} $CLOSE_LATER }"
        "one of the class it extends" | "export class Base { @Inject protected recorder!: Recorder; $CLOSE } @Singleton @Bean({ preDestroy: 'close' }) export class My extends Base { use(): void {} }"
        "a method the factory names"  | "export class My { constructor(private readonly recorder: Recorder) {} use(): void {} $CLOSE } $MADE"
        "an async one of a factory"   | "export class My { constructor(private readonly recorder: Recorder) {} use(): void {} $CLOSE_LATER } $MADE"
        "one of an interface it makes" | "export interface My { use(): void; close(): void; } export class Other implements My { constructor(private readonly recorder: Recorder) {} use(): void {} $CLOSE } ${MADE.replace('new My', 'new Other')}"
    }

    void "a method that a class or a factory names to run before destruction has to be a public one without parameters: #method"() {
        expect:
        buildErrors("test", IMPORTS + """
@Singleton
@Bean({ preDestroy: "$named" })
export class Test {
    $method
}
""").any { it.contains("@Bean defines a preDestroy method that does not exist or is not public: $named") }

        and: "with advice or without"
        ["", "@Traced"].every { String advice ->
            buildErrors("test", IMPORTS + TRACED + """
export class Test {
    $method

    use(): void {
    }
}

@Factory
export class Tests {
    @Bean({ preDestroy: "$named" })
    @Prototype
    $advice
    test(): Test {
        return new Test();
    }
}
""").any { it.contains("@Bean method defines a preDestroy method that does not exist or is not public: $named") }
        }

        where:
        named      | method
        "notthere" | "close(): void { }"
        "close"    | "private close(): void { }"
        "close"    | "protected close(): void { }"
        "close"    | "close(context: unknown): void { }"
    }

    void "a method of a factory names the method of what it makes that runs before destruction: #what"() {
        given:
        ApplicationContext context = contextOf("""
$advice

export interface Closing {
    close(): void;
}

export class AbstractDisposable implements Closing {
    recorder!: Recorder;

    close(): void {
        this.recorder.record("close");
    }

    @PreDestroy
    shutdown(): void {
        this.recorder.record("shutdown");
    }
}

export class Disposable extends AbstractDisposable {
    use(): string {
        this.recorder.record("use");
        return "used";
    }
}

@Factory
export class DisposableFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Bean({ preDestroy: "close" })
    $scope
    ${advice ? '@Traced' : ''}
    disposable(): Disposable {
        const made = new Disposable();
        made.recorder = this.recorder;
        return made;
    }
}
""")
        def loop = eventLoops(context).loops()[0]
        def disposable = loop.submit { context.getBean(type(context, "Disposable")) }.get(5, TimeUnit.SECONDS)

        when: "the calls are made on the loop that made the object, so that there is one"
        loop.submit {
            disposable.use()
            if (scope == "@Prototype") {
                context.destroyBean(disposable)
            }
        }.get(5, TimeUnit.SECONDS)
        context.close()

        then: "what the class marks itself does not run, as the class is no bean of its own"
        recorded() == expected

        where:
        what                                         | advice           | scope        | expected
        "a prototype"                                | ""               | "@Prototype" | ["use", "close"]
        "a singleton"                                | ""               | "@Singleton" | ["use", "close"]
        "a prototype with advice"                    | TRACED           | "@Prototype" | ["AROUND:use", "use", "close"]
        "a singleton with advice"                    | TRACED           | "@Singleton" | ["AROUND:use", "use", "close"]
        "a prototype with advice around destruction" | TRACED_LIFECYCLE | "@Prototype" | ["AROUND:use", "use", "PRE_DESTROY:close", "close"]
    }

    void "a factory names a method of a Java interface to run before destruction, and one that gives a value"() {
        given:
        ApplicationContext context = contextOf('''
export class Test {
    shutdown(): Test {
        return this;
    }
}

@Factory
export class TestFactory {
    @Bean({ preDestroy: "shutdown" })
    @Singleton
    myService(): ExecutorService {
        return Executors.newFixedThreadPool(1);
    }

    @Bean({ preDestroy: "shutdown" })
    @Singleton
    test(): Test {
        return new Test();
    }
}
''')
        def service = context.getBean(ExecutorService)
        def test = context.getBean(type(context, "Test"))

        when:
        context.destroyBean(ExecutorService)
        context.destroyBean(type(context, "Test"))

        then:
        service.isShutdown()
        !service.is(context.getBean(ExecutorService))
        !test.is(context.getBean(type(context, "Test")))

        cleanup:
        context.close()
    }

    void "destruction that fails still destroys the dependents and tells the listeners: #what"() {
        given:
        ApplicationContext context = contextOf("""
@Prototype
@OneObject
export class Good {
    @Inject
    private recorder!: Recorder;

    @PreDestroy
    dispose(): void {
        this.recorder.record("good");
    }
}

@Prototype
@OneObject
export class Bad {
    @Inject
    private recorder!: Recorder;

    @PreDestroy
    $async dispose(): $result {
        this.recorder.record("bad");
        $bad
    }
}

@Prototype
@OneObject
export class Subject {
    constructor(private readonly recorder: Recorder, good: Good, bad: Bad) {
    }

    @PreDestroy
    $async dispose(): $result {
        this.recorder.record("owner");
        $owner
    }
}

@Singleton
@OneObject
export class Destroyed implements BeanDestroyedEventListener<Subject> {
    @Inject
    private recorder!: Recorder;

    onDestroyed(event: BeanDestroyedEvent<Subject>): void {
        this.recorder.record("destroyed");
    }
}
""")
        def registration = context.getBeanRegistration(type(context, "Subject"), null)

        when:
        context.destroyBean(registration)

        then: "an exception of disposal is logged, as that of a Java bean is"
        noExceptionThrown()
        recorded() == ["owner", "bad", "good", "destroyed"]

        when: "it is destroyed again"
        registration.close()
        context.destroyBean(registration)

        then:
        recorded().size() == 4

        cleanup:
        context.close()

        where:
        what                    | async   | result          | bad                         | owner
        "the bean throws"       | ""      | "void"          | ""                          | 'throw new Error("owner");'
        "a dependent throws"    | ""      | "void"          | 'throw new Error("bad");'   | ""
        "promises are rejected" | "async" | "Promise<void>" | 'throw new Error("bad");'   | 'throw new Error("owner");'
    }

    void "destruction asked for again while it runs is done once"() {
        given:
        ApplicationContext context = contextOf('''
@Prototype
@OneObject
export class Subject {
    @Inject
    private recorder!: Recorder;

    @PreDestroy
    dispose(): void {
        this.recorder.record("dispose");
    }
}

@Singleton
@OneObject
export class Callbacks implements BeanPreDestroyEventListener<Subject>, BeanDestroyedEventListener<Subject> {
    private registration!: BeanRegistration<Subject>;

    constructor(private readonly context: BeanContext, private readonly recorder: Recorder) {
    }

    keep(registration: BeanRegistration<Subject>): void {
        this.registration = registration;
    }

    onPreDestroy(event: BeanPreDestroyEvent<Subject>): Subject {
        this.recorder.record("before");
        this.registration.close();
        this.context.destroyBean(this.registration);
        return event.getBean();
    }

    onDestroyed(event: BeanDestroyedEvent<Subject>): void {
        this.recorder.record("after");
    }
}
''')
        def callbacks = context.getBean(type(context, "Callbacks"))
        def registration = context.getBeanRegistration(type(context, "Subject"), null)
        callbacks.keep(registration)

        when:
        CompletableFuture.allOf(*(1..3).collect { CompletableFuture.runAsync { context.destroyBean(registration) } }).get(10, TimeUnit.SECONDS)

        then:
        recorded() == ["before", "dispose", "after"]

        cleanup:
        context.close()
    }
}
