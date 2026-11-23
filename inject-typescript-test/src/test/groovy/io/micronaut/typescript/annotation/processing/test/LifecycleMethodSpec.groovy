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
import io.micronaut.inject.BeanDefinition
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * The methods Micronaut calls on a TypeScript bean as the definition of the bean has them, whatever their visibility.
 */
class LifecycleMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
'''

    void "a method that runs after injection makes no bean of a class"() {
        expect:
        buildBeanDefinition("test", "Test", IMPORTS + '''
export class Test {
    @PostConstruct
    init(): void {
    }
}
''') == null
    }

    void "the methods of a bean that run after injection and before destruction take beans: #access"() {
        given:
        String source = IMPORTS + """
@Singleton
export class Foo {
    name(): string {
        return "foo";
    }
}

@Executable
@Singleton
export class MyBean {
    private foo: Foo | null = null;

    @Inject
    private another!: Foo;

    private injected: Foo | null = null;

    constructor(private readonly recorder: Recorder) {
    }

    getFoo(): Foo | null {
        return this.foo;
    }

    @Inject
    $access setInjected(foo: Foo): void {
        this.injected = foo;
    }

    @PostConstruct
    $access init(foo: Foo): void {
        this.foo = foo;
        this.recorder.record("init " + foo.name() + " " + (this.injected === foo && this.another === foo));
    }

    @PreDestroy
    $access setFoo(foo: Foo): void {
        this.foo = null;
        this.recorder.record("set " + foo.name());
    }

    @PreDestroy
    $access close(): void {
        this.recorder.record("close");
    }
}
"""
        BeanDefinition definition = buildBeanDefinition("test", "MyBean", source)

        expect:
        definition.preDestroyMethods*.name.sort() == ["close", "setFoo"]
        definition.postConstructMethods*.name == ["init"]
        definition.postConstructMethods[0].arguments*.type*.name == ["test.Foo"]

        when:
        ApplicationContext context = buildContext(source)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        def bean = getBean(context, "app.MyBean")

        then:
        bean.getFoo().name() == "foo"
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["init foo true"] * 2

        when:
        context.close()

        then:
        recorder.recorded().drop(2).collect { it.replaceAll(/ on .*/, "") }.sort() == ["close", "close", "set foo", "set foo"]

        where:
        access << ["", "protected", "private"]
    }

    void "a method with a # name takes no decorator, so it is called by one that does"() {
        expect:
        buildErrors("test", IMPORTS + '''
@Singleton
export class MyBean {
    @PostConstruct
    #init(): void {
    }
}
''').any { it.contains("TS1206") }

        when:
        ApplicationContext context = buildContext(IMPORTS + '''
@Singleton
export class MyBean {
    #state = "cold";

    #init(): void {
        this.#state = "warm";
    }

    @PostConstruct
    private start(): void {
        this.#init();
    }

    state(): string {
        return this.#state;
    }
}
''')

        then:
        getBean(context, "app.MyBean").state() == "warm"

        cleanup:
        context?.close()
    }

    private static final String OVERRIDES = IMPORTS + '''
export class Base {
    @Inject
    protected recorder!: Recorder;

    @PostConstruct
    protected init(): void {
        this.recorder.record("base");
    }
}

@Singleton
export class Overriding extends Base {
    protected override init(): void {
        this.recorder.record("never");
    }
}

@Singleton
export class Marked extends Base {
    @PostConstruct
    protected override init(): void {
        this.recorder.record("marked");
    }
}

@Singleton
export class Inheriting extends Base {
}
'''

    @PendingFeature(reason = "A protected method is no method of the Java type, so it does not hide the one of the class it extends, which JavaScript answers with the override")
    void "a protected override without the decorator is not called, as in Java"() {
        given:
        ApplicationContext context = buildContext(OVERRIDES)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        getBean(context, "app.Overriding")

        then:
        recorder.recorded() == []

        cleanup:
        context.close()
    }

    void "a class that overrides a method Micronaut calls has the method of the class"() {
        given:
        ApplicationContext context = buildContext(OVERRIDES)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        getBean(context, name)

        then:
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") }.unique() == expected

        cleanup:
        context.close()

        where:
        name             | expected
        "app.Marked"     | ["marked"]
        "app.Inheriting" | ["base"]
    }
}
