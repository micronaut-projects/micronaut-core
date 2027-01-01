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

import io.micronaut.aop.Around
import io.micronaut.aop.Intercepted
import io.micronaut.aop.InterceptorBinding
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.DirectScopedConn
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.DirectScopedLoggedConn
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.MappedScopedConn
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.MetaMappedScopedConn
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.MetaMappedScopedLoggedConn
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.ProducerTestLogged
import io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy.ProducerTestScopeImpl

/**
 * A method of a factory that makes an object of a type which has a scope with a scoped proxy. The method does not take
 * the proxy of that scope where it says a scope or a qualifier of its own, whether the scope is written on the type
 * or an annotation is mapped to it. The type is a TypeScript class, or a Java class whose annotations are read from
 * its class file.
 */
class ScopedProxyProducerSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = "java:io.micronaut.typescript.annotation.processing.test.fixture.scopedproxy"

    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder, new ProducerTestScopeImpl())
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private static String source(String typeDecorators, String producerDecorators) {
        return """
import { Around, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Factory } from "java:io.micronaut.context.annotation";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { MappedProducerTestScope, MetaMappedProducerTestScope, ProducerTestScope } from "$FIXTURES";
import { Named, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Logged = annotation(Around);
export const Lazy = annotation(Around({ lazy: true }));
export const Eager = annotation(Around({ lazy: false }));

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        const result = context.proceed();
        this.recorder.record("" + result);
        return result;
    }
}

$typeDecorators
export class Conn {
    called = "class";

    value(): string {
        return this.called;
    }
}

@Factory
export class ConnFactory {
    @Singleton
    @Named("second")
    $producerDecorators
    second(): Conn {
        const conn = new Conn();
        conn.called = "second";
        return conn;
    }
}
"""
    }

    private static Class<?> conn(ApplicationContext context) {
        return context.classLoader.loadClass("app.Conn")
    }

    private static BeanDefinition<?> second(ApplicationContext context, Class<?> type = conn(context)) {
        return context.getBeanDefinition(type, Qualifiers.byName("second"))
    }

    private static Map<String, Object> aroundMembers(ApplicationContext context) {
        return second(context).getValues(Around.name).collectEntries { member, value -> [(member.toString()): value] }
    }

    private static List<String> interceptorBindings(BeanDefinition<?> definition) {
        return definition.getAnnotationValuesByType(InterceptorBinding).collect { it.stringValue().orElse(null) }
    }

    void "a named producer of a class with a #description scoped proxy scope produces no proxy"() {
        given:
        ApplicationContext context = buildContext(source(scope, ""))
        Class<?> type = conn(context)

        when:
        def produced = context.getBean(type, Qualifiers.byName("second"))
        def classBean = context.getBean(context.getBeanDefinitions(type).find { !it.stringValue(AnnotationUtil.NAMED).isPresent() })

        then:
        !(produced instanceof Intercepted)
        !second(context).hasStereotype(Around)
        produced.value() == "second"
        classBean instanceof Intercepted
        classBean.value() == "class"

        cleanup:
        context.close()

        where:
        description   | scope
        "direct"      | "@ProducerTestScope"
        "mapped"      | "@MappedProducerTestScope"
        "meta-mapped" | "@MetaMappedProducerTestScope"
    }

    void "a named producer of a class with a #description scoped proxy scope and a binding written on it produces no proxy"() {
        given:
        ApplicationContext context = buildContext(source(scope + "\n@InterceptorBinding({ kind: InterceptorKind.AROUND_CONSTRUCT, value: Logged })", ""))
        Class<?> type = conn(context)

        when:
        def produced = context.getBean(type, Qualifiers.byName("second"))
        def classBean = context.getBean(context.getBeanDefinitions(type).find { !it.stringValue(AnnotationUtil.NAMED).isPresent() })

        then:
        !(produced instanceof Intercepted)
        interceptorBindings(second(context)) == ["app.Logged"]
        produced.value() == "second"
        classBean.value() == "class"

        cleanup:
        context.close()

        where:
        description   | scope
        "direct"      | "@ProducerTestScope"
        "meta-mapped" | "@MetaMappedProducerTestScope"
    }

    void "a producer keeps the scoped proxy scope it declares itself with a #description scope on the class"() {
        given:
        ApplicationContext context = buildContext(source(scope, "@ProducerTestScope"))

        when:
        def produced = context.getBean(conn(context), Qualifiers.byName("second"))

        then:
        produced instanceof Intercepted
        aroundMembers(context) == [proxyTarget: true, lazy: true]
        produced.value() == "second"

        cleanup:
        context.close()

        where:
        description   | scope
        "direct"      | "@ProducerTestScope"
        "mapped"      | "@MappedProducerTestScope"
        "meta-mapped" | "@MetaMappedProducerTestScope"
    }

    void "a named producer keeps the around advice of #where with a #description scoped proxy scope on the class"() {
        given:
        ApplicationContext context = buildContext(onClass ? source(scope + " @Logged", "") : source(scope, "@Logged"))

        when:
        def produced = context.getBean(conn(context), Qualifiers.byName("second"))
        def value = produced.value()

        then:
        produced instanceof Intercepted
        aroundMembers(context).isEmpty()
        interceptorBindings(second(context)) == ["app.Logged"]
        value == "second"
        recorded() == ["second"]

        cleanup:
        context.close()

        where:
        [onClass, description, scope] << [[true, false], [
            ["direct", "@ProducerTestScope"],
            ["mapped", "@MappedProducerTestScope"],
            ["meta-mapped", "@MetaMappedProducerTestScope"]
        ]].combinations().collect { [it[0], it[1][0], it[1][1]] }
        where = onClass ? "the class" : "its own"
    }

    void "a named producer keeps the around member the first advice #advice gives on a class with a #description scoped proxy scope"() {
        given:
        ApplicationContext context = buildContext(source(scope + " " + advice, ""))

        expect:
        aroundMembers(context) == [lazy: firstLazy]

        cleanup:
        context.close()

        where:
        description   | scope                          | advice         | firstLazy
        "direct"      | "@ProducerTestScope"           | "@Lazy @Eager" | true
        "direct"      | "@ProducerTestScope"           | "@Eager @Lazy" | false
        "meta-mapped" | "@MetaMappedProducerTestScope" | "@Lazy @Eager" | true
        "meta-mapped" | "@MetaMappedProducerTestScope" | "@Eager @Lazy" | false
    }

    private static String javaSource(Class<?> producedType) {
        return """
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { ${producedType.simpleName} } from "$FIXTURES";
import { Named, Singleton } from "java:jakarta.inject";

@Factory
export class ConnFactory {
    @Bean
    @Singleton
    @Named("second")
    second(): ${producedType.simpleName} {
        return new ${producedType.simpleName}();
    }
}
"""
    }

    void "a named producer of a Java class with a #description scoped proxy scope produces no proxy"() {
        given:
        ApplicationContext context = buildContext(javaSource(producedType))

        when:
        BeanDefinition<?> produced = second(context, producedType)

        then:
        !produced.isProxy()
        !produced.hasStereotype(Around)
        interceptorBindings(produced).isEmpty()
        context.getBean(producedType, Qualifiers.byName("second")).value() == "conn"

        cleanup:
        context.close()

        where:
        description   | producedType
        "direct"      | DirectScopedConn
        "mapped"      | MappedScopedConn
        "meta-mapped" | MetaMappedScopedConn
    }

    void "a named producer keeps only the around advice of a Java class with a #description scoped proxy scope"() {
        given:
        ApplicationContext context = buildContext(javaSource(producedType))

        when:
        BeanDefinition<?> produced = second(context, producedType)

        then:
        produced.getValues(Around.name).isEmpty()
        interceptorBindings(produced) == [ProducerTestLogged.name]

        cleanup:
        context.close()

        where:
        description   | producedType
        "direct"      | DirectScopedLoggedConn
        "meta-mapped" | MetaMappedScopedLoggedConn
    }
}
