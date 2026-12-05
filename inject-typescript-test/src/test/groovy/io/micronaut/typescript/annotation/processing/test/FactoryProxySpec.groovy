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
import io.micronaut.context.annotation.Factory
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.type.Argument
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

/**
 * Advice around the methods of a factory written in TypeScript, and proxies that stand in front of what it makes.
 */
class FactoryProxySpec extends AbstractTypeScriptTypeElementSpec {

    private Map<String, AnnotationMapper> mappers = [:]

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    private static List<String> calls(Recorder recorder) {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    void "methods inherited from an abstract class make beans of each factory that extends it"() {
        given:
        ApplicationContext context = buildContext('''
import { Factory, Replaces } from "java:io.micronaut.context.annotation";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { Singleton } from "java:jakarta.inject";

export class Product {
    name(): string {
        return "product";
    }
}

export abstract class AbstractFactory {
    @Singleton
    product(): Product {
        return new Product();
    }
}

@Factory
export class FirstFactory extends AbstractFactory {
}

@Factory
export class SecondFactory extends AbstractFactory {
}

export abstract class Publisher {
    abstract name(): string;
}

export class MockPublisher extends Publisher {
    name(): string {
        return "mock";
    }
}

export class ConcretePublisher extends Publisher {
    name(): string {
        return "concrete";
    }
}

export interface PublisherFactory {
    createPublisher(): Publisher;
}

@Singleton
export class DefaultPublisherFactory implements PublisherFactory {
    createPublisher(): Publisher {
        return new ConcretePublisher();
    }
}

export abstract class MockPublisherFactory {
    @Refreshable
    @Singleton
    @Replaces(PublisherFactory)
    createPublisher(): Publisher {
        return new MockPublisher();
    }
}

@Factory
export class MyMockPublisherFactory extends MockPublisherFactory {
}
''', ["micronaut.server.port": -1], true)
        def publisher = getBean(context, "app.Publisher")

        expect:
        context.getBeansOfType(type(context, "Product"))*.name() == ["product", "product"]

        and:
        publisher instanceof InterceptedProxy
        publisher.name() == "mock"
        publisher.interceptedTarget().getClass().simpleName == "MockPublisher"
        context.getBeanDefinition(type(context, "Publisher")).getClass().name.contains("MyMockPublisherFactory")

        cleanup:
        context.close()
    }

    private static final String ADVICE = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, Executable, Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { Runnable } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export const Mutating = annotation(Around);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getMethodName());
        for (const parameter of context.getParameters().values()) {
            if (parameter.getName() === "name") {
                parameter.setValue("changed");
            }
        }
        return context.proceed();
    }
}

'''

    void "advice on the class of a factory is around its methods, and not around what they make"() {
        given:
        ApplicationContext context = buildContext(ADVICE + '''
export class Product {
    constructor(private readonly called: string) {
    }

    @Executable
    describe(name: string): string {
        return this.called + " " + name;
    }
}

@Factory
@Mutating
export class ProductFactory {
    @Bean
    @Prototype
    @Executable
    product(@Parameter name: string): Product {
        return new Product(name);
    }
}
''')
        Recorder recorder = new Recorder()
        context.registerSingleton(recorder)
        def product = context.createBean(type(context, "Product"), "original")

        expect:
        context.getBeanDefinition(type(context, "ProductFactory")).executableMethods*.methodName == ["product"]
        context.getBeanDefinition(type(context, "Product")).executableMethods*.methodName.contains("describe")
        product.describe("original") == "changed original"
        calls(recorder).unique() == ["product"]

        cleanup:
        context.close()
    }

    void "what is exposed of a bean that is advised, and a type it does not have"() {
        given:
        String source = ADVICE + '''
export class Task implements Runnable {
    run(): void {
    }
}

export class Product {
}

@Factory
export class TaskFactory {
    @Prototype
    @Bean({ typed: [EXPOSED] })
    @Mutating
    task(): Task {
        return new Task();
    }
}
'''
        ApplicationContext context = buildContext(source.replace("EXPOSED", "Runnable"))

        expect:
        context.getBeanDefinition(Runnable).exposedTypes == [Runnable] as Set
        buildErrors("app", source.replace("EXPOSED", "Product")).any { it.contains("Bean defines an exposed type [app.Product] that is not implemented by the bean type") }

        cleanup:
        context.close()
    }

    void "an annotation that is mapped to a factory, with the advice it brings"() {
        given:
        mappers["app.TestConfiguration"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "app.TestConfiguration"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(Factory).build(), AnnotationValue.builder("app.Mutating").build()]
            }
        }
        ApplicationContext context = buildContext(ADVICE + '''
export const TestConfiguration = annotation();

export class MyBean {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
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
        context.registerSingleton(new Recorder())
        def definition = context.getBeanDefinition(type(context, "MyConfiguration"))

        expect:
        definition.hasAnnotation(Factory)
        definition.hasAnnotation("app.Mutating")
        context.getBean(type(context, "MyBean")).name() == "default"
        context.getBean(type(context, "MyConfiguration")).myBean().name() == "default"

        cleanup:
        context.close()
    }

    private static final String PROXIES = '''
import { Factory } from "java:io.micronaut.context.annotation";
import { ScopedProxy } from "java:io.micronaut.runtime.context.scope";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export const TestAnn = annotation(ScopedProxy);
export const TestQ = annotation(Qualifier);

export class Test {
    test(): string {
        return "tested";
    }
}

export abstract class Generic<T> {
    abstract test(): T;
}

export class StringTest extends Generic<string> {
    test(): string {
        return "good";
    }
}

export class IntegerTest extends Generic<int> {
    test(): int {
        return 1;
    }
}

@Factory
export class TestFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @Singleton
    @TestAnn
    DECORATOR
    test(): Test {
        this.recorder.record("made");
        return new Test();
    }

    @Singleton
    @TestAnn
    testString(): Generic<string> {
        return new StringTest();
    }

    @Singleton
    @TestAnn
    testInteger(): Generic<int> {
        return new IntegerTest();
    }
}
'''

    void "a scoped proxy of what a factory makes has the object made when it is first called #decorator"() {
        given:
        ApplicationContext context = buildContext(PROXIES.replace("DECORATOR", decorator))
        Recorder recorder = new Recorder()
        context.registerSingleton(recorder)

        when:
        def bean = decorator ? context.getBean(type(context, "Test"), Qualifiers.byStereotype("app.TestQ")) : context.getBean(type(context, "Test"))

        then: "the proxy of a TypeScript class has no JavaScript object of its own"
        bean instanceof InterceptedProxy
        calls(recorder) == []

        when:
        String result = bean.test()

        then:
        result == "tested"
        calls(recorder).unique() == ["made"]

        cleanup:
        context.close()

        where:
        decorator << ["", "@TestQ"]
    }

    void "scoped proxies are found by their type arguments"() {
        given:
        ApplicationContext context = buildContext(PROXIES.replace("DECORATOR", ""))
        context.registerSingleton(new Recorder())

        expect:
        context.getBean(Argument.of(type(context, "Generic"), String)).test() == "good"
        context.getBean(Argument.of(type(context, "Generic"), Integer)).test() == 1

        cleanup:
        context.close()
    }

    void "a class whose constructor takes something is proxied only by an annotation that says so"() {
        given:
        String source = '''
import { Around } from "java:io.micronaut.aop";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { ThreadLocal } from "java:io.micronaut.runtime.context.scope";
import { annotation } from "micronaut";

export class Named {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

export const Warning = annotation(Around({ proxyTarget: true, proxyTargetMode: Around.ProxyTargetConstructorMode.WARN }));
export const Allowing = annotation(Around({ proxyTarget: true, proxyTargetMode: Around.ProxyTargetConstructorMode.ALLOW }));

@Factory
export class NamedFactory {
    @Bean
    @DECORATOR
    named(): Named {
        return new Named("foo");
    }
}
'''
        ApplicationContext context = buildContext(source.replace("DECORATOR", decorator))

        expect:
        context.getBean(type(context, "Named")).name() == "foo"
        buildErrors("app", source.replace("DECORATOR", "ThreadLocal"))
            .any { it.contains("The produced type from a factory which has AOP proxy advice specified must define an accessible no arguments constructor") }

        cleanup:
        context.close()

        where:
        decorator << ["Warning", "Allowing"]
    }
}
