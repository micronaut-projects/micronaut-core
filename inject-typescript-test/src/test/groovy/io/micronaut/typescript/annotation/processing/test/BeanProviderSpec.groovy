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
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.context.exceptions.NonUniqueBeanException
import io.micronaut.core.type.Argument
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * Providers of beans that a TypeScript class is given, and beans that live for an injection alone.
 */
class BeanProviderSpec extends AbstractTypeScriptTypeElementSpec {

    private boolean allowEmptyProviders = false
    // the Java bean the TypeScript beans are given, which has to be there before the application starts
    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.allowEmptyProviders(allowEmptyProviders)
        contextBuilder.singletons(recorder)
    }

    void "a class that is a provider is a bean of its own type, with #provider"() {
        given:
        BeanDefinitionReference reference = buildBeanDefinitionReference("app", "Test", '''
import { BeanProvider } from "java:io.micronaut.context";
import { Provider, Singleton } from "java:jakarta.inject";

export class Foo {
}

@Singleton
export class Test implements IMPLEMENTED {
    get(): Foo {
        return new Foo();
    }
}
'''.replace("IMPLEMENTED", provider))

        expect:
        reference.beanType.name == "app.Test"

        where:
        provider << ["Provider<Foo>", "BeanProvider.Required<Foo>"]
    }

    void "the definition of a class that takes a provider requires the bean, with #provider"() {
        given:
        BeanDefinitionReference reference = buildBeanDefinitionReference("app", "Test", '''
import type { BeanProvider } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";
import type { Provider } from "java:jakarta.inject";

@Singleton
export class Foo {
}

@Singleton
export class Test {
    constructor(private readonly provider: PROVIDER<Foo>) {
    }
}
'''.replace("PROVIDER", provider))
        def definition = reference.load()

        expect:
        reference.beanType.name == "app.Test"
        definition.constructor.arguments[0].typeParameters*.type*.name == ["app.Foo"]
        definition.constructor.arguments[0].isProvider()
        definition.requiredComponents.contains(reference.class.classLoader.loadClass("app.Foo"))

        where:
        provider << ["Provider", "BeanProvider"]
    }

    void "a provider of a bean that is missing answers so when it is asked"() {
        given:
        ApplicationContext context = buildContext('''
import type { BeanProvider } from "java:io.micronaut.context";
import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Foo {
    name(): string {
        return "foo";
    }
}

export class Bar {
}

@Singleton
export class Test {
    @Inject provider!: BeanProvider<Foo>;
    @Inject barProvider!: BeanProvider<Bar>;

    constructor(private readonly own: BeanProvider<Foo>, private readonly missing: BeanProvider<Bar>) {
    }

    read(): string {
        return `${this.own.isPresent()} ${this.missing.isPresent()} ${this.own.get().name()} ${this.own.find(null).isPresent()} ${this.missing.find(null).isPresent()} ${this.own.get() instanceof Foo}`;
    }

    fail(): void {
        this.missing.get();
    }
}
''')
        def bean = getBean(context, "app.Test")
        def foo = context.classLoader.loadClass("app.Foo")
        def fooProvider = context.getProvider(foo)

        expect:
        bean.read() == "true false foo true false true"
        bean.provider.get().is(fooProvider.get())
        fooProvider.get().is(context.getProvider(Argument.of(foo)).get())
        fooProvider.asJakartaProvider().get().is(fooProvider.get())
        bean.provider.definition.beanType == foo

        when:
        bean.barProvider.get()

        then:
        thrown(NoSuchBeanException)

        when:
        bean.barProvider.getDefinition()

        then:
        thrown(NoSuchBeanException)

        when: "and a class of TypeScript that does not catch it has the exception thrown to its caller"
        bean.fail()

        then:
        thrown(NoSuchBeanException)

        cleanup:
        context.close()
    }

    void "a provider looks for a bean with the qualifier of its injection point, and with another"() {
        given:
        ApplicationContext context = buildContext('''
import type { BeanProvider } from "java:io.micronaut.context";
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const OneQualifier = annotation(Qualifier);
export const TwoQualifier = annotation(Qualifier);

export interface BeanNumber {
    name(): string;
}

@OneQualifier
@Singleton
export class BeanOne implements BeanNumber {
    name(): string {
        return "one";
    }
}

@OneQualifier
@TwoQualifier
@Singleton
export class BeanOneTwo implements BeanNumber {
    name(): string {
        return "one-two";
    }
}

@Singleton
export class Test {
    @Inject @OneQualifier provider!: BeanProvider<BeanNumber>;

    constructor(@TwoQualifier private readonly two: BeanProvider<BeanNumber>) {
    }

    names(): string {
        return this.two.find(null).get().name() + " " + this.two.get(null).name() + " " + this.two.get().name();
    }
}
''')
        def bean = getBean(context, "app.Test")
        def metadata = new MutableAnnotationMetadata()
        metadata.addDeclaredAnnotation("app.TwoQualifier", Collections.emptyMap())

        expect:
        bean.provider.isPresent()
        bean.names() == "one-two one-two one-two"
        bean.provider.find(Qualifiers.byAnnotation(metadata, "app.TwoQualifier")).get().name() == "one-two"
        bean.provider.get(Qualifiers.byAnnotation(metadata, "app.TwoQualifier")).name() == "one-two"

        when:
        bean.provider.find(null)

        then:
        thrown(NonUniqueBeanException)

        when:
        bean.provider.get(null)

        then:
        thrown(NonUniqueBeanException)

        cleanup:
        context.close()
    }

    void "a missing jakarta provider fails the bean, unless empty providers are allowed #decorators"() {
        given:
        allowEmptyProviders = allowed
        ApplicationContext context = buildContext('''
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import type { Provider } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const MyQualifier = annotation<{ name?: string }>(Qualifier);

@Singleton
export class Test {
    @Inject DECORATORS stringProvider!: Provider<string>;

    read(): string {
        return this.stringProvider.get();
    }
}
'''.replace("DECORATORS", decorators))
        String failure
        try {
            def bean = getBean(context, "app.Test")
            assert bean.stringProvider != null
            try {
                failure = bean.read()
            } catch (NoSuchBeanException e) {
                failure = e.message
            }
        } catch (BeanInstantiationException e) {
            failure = "not created"
        }

        expect:
        failure.contains(message)

        cleanup:
        context.close()

        where:
        allowed | decorators                       | message
        true    | ""                               | "No bean of type [java.lang.String] exists"
        true    | "@MyQualifier"                   | "No bean of type [java.lang.String] exists for the given qualifier: @MyQualifier"
        true    | '@MyQualifier({ name: "Bob" })'  | "No bean of type [java.lang.String] exists for the given qualifier: @MyQualifier"
        false   | ""                               | "not created"
    }

    private static final String INJECT_SCOPE = '''
import { InjectScope, Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import type { BeanPreDestroyEvent, BeanPreDestroyEventListener } from "java:io.micronaut.context.event";
import { PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Prototype
export class Other {
    @Inject private recorder!: Recorder;

    use(): void {
    }

    @PreDestroy
    close(): void {
        this.recorder.record("other closed");
    }
}

@Prototype
export class Connection {
    @Inject private recorder!: Recorder;

    constructor(private readonly other: Other) {
    }

    use(): void {
        this.other.use();
        this.recorder.record("used");
    }

    @PreDestroy
    close(): void {
        this.recorder.record("connection closed");
    }
}

@Prototype
export class Resource {
}

@Singleton
export class ResourceListener implements BeanPreDestroyEventListener<Resource> {
    constructor(private readonly recorder: Recorder) {
    }

    onPreDestroy(event: BeanPreDestroyEvent<Resource>): Resource {
        this.recorder.record("resource destroyed");
        return event.getBean();
    }
}

@Singleton
@OneObject
export class Test {
    constructor(@InjectScope first: Connection, @InjectScope resource: Resource) {
        first.use();
    }

    @Inject
    init(@InjectScope second: Connection): void {
        second.use();
    }
}
'''

    void "a bean that is injected for the injection alone is destroyed when that is done, which a listener is told"() {
        given:
        ApplicationContext context = buildContext(INJECT_SCOPE)
        getBean(context, "app.Test")

        expect:
        recorder.recorded().count { it.startsWith("resource destroyed") } == 1

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "JavaScript constructs its object when Micronaut has injected the bean, and has destroyed what it injected for that alone")
    void "a bean that is injected for the injection alone can be used until it is destroyed"() {
        given:
        ApplicationContext context = buildContext(INJECT_SCOPE)
        getBean(context, "app.Test")
        List<String> calls = recorder.recorded().collect { it.replaceAll(/ on .*/, "") }

        expect:
        calls.countBy { it } == ["used": 2, "connection closed": 2, "other closed": 2, "resource destroyed": 1]
        calls.lastIndexOf("used") < calls.indexOf("connection closed")

        cleanup:
        context.close()
    }
}
