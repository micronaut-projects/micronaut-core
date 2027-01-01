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
import io.micronaut.context.BeanContext
import io.micronaut.context.BeanContextConfigurable
import io.micronaut.context.EnvironmentConfigurable
import io.micronaut.context.env.Environment
import io.micronaut.context.env.PropertySource
import io.micronaut.core.order.Ordered
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.inject.DelegatingBeanDefinition

/**
 * The values code keeps on the definition of a TypeScript bean: for how long they are kept depends on what the build
 * wrote into the definition, the property placeholders and the evaluated expressions of its annotations.
 */
class KeptValuesSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { EachProperty, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const Label = annotation<{ value: string }>();

@Singleton
@Label("plain")
export class Plain {
}

@Singleton
@Label("${cached.label}")
export class Placeholder {
}

@Singleton
@Label("#{ 'evaluated' }")
export class Evaluated {
}

@Singleton
@Label("member")
export class EvaluatedMember {
    constructor(@Value("#{ 1 + 1 }") two: int) {
    }
}
'''

    private static BeanDefinition<?> definition(ApplicationContext context, String name) {
        return context.getBeanDefinition(context.classLoader.loadClass("app." + name))
    }

    void "a value is computed once and kept for its key, a null one too, apart from the unevaluated value of the key"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        BeanDefinition<?> definition = definition(context, "Plain")
        int calls = 0

        when:
        def first = definition.getCachedValue(Name, d -> { calls++; new Name(d.stringValue("app.Label").orElseThrow()) })
        def second = definition.getCachedValue(Name, d -> { calls++; new Name("other") })

        then:
        first.value() == "plain"
        second.is(first)
        calls == 1

        when: "another key"
        def other = definition.getCachedValue(Other, d -> { calls++; new Other() })
        def unevaluated = definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() })

        then:
        definition.getCachedValue(Other, d -> { calls++; new Other() }).is(other)
        definition.getCachedValue(Name, d -> { calls++; new Name("other") }).is(first)
        !unevaluated.is(other)
        definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() }).is(unevaluated)
        calls == 3

        and: "a null value"
        definition.getCachedValue(String, d -> { calls++; null }) == null
        definition.getCachedValue(String, d -> { calls++; "x" }) == null
        calls == 4

        cleanup:
        context.close()
    }

    void "a factory that throws keeps nothing, and a factory may ask the definition for values"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        BeanDefinition<?> definition = definition(context, "Plain")

        when:
        definition.getCachedValue(Name, d -> { throw new IllegalStateException("failed") })

        then:
        thrown(IllegalStateException)

        when:
        def name = definition.getCachedValue(Name, d -> new Name("after"))

        then:
        definition.getCachedValue(Name, d -> new Name("again")).is(name)

        when: "the same key"
        Other inner = null
        def outer = definition.getCachedValue(Other, d -> {
            inner = d.getCachedValue(Other, d2 -> new Other())
            new Other()
        })

        then: "the value of the call that finished first is kept"
        outer.is(inner)
        definition.getCachedValue(Other, d -> new Other()).is(inner)

        cleanup:
        context.close()
    }

    void "a value derived from property placeholders is computed again when the properties change"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["cached.label": "first"])
        BeanDefinition<?> definition = definition(context, "Placeholder")
        def factory = { BeanDefinition<?> d -> new Name(d.stringValue("app.Label").orElseThrow()) }

        when:
        def first = definition.getCachedValue(Name, factory)

        then:
        first.value() == "first"
        definition.getCachedValue(Name, factory).is(first)

        when:
        context.environment.addPropertySource(PropertySource.of("override", ["cached.label": "second"], Ordered.HIGHEST_PRECEDENCE))
        def second = definition.getCachedValue(Name, factory)

        then:
        second.value() == "second"
        definition.getCachedValue(Name, factory).is(second)

        cleanup:
        context.close()
    }

    void "a definition with an evaluated expression #where keeps the unevaluated value and not the value"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        BeanDefinition<?> definition = definition(context, name)
        int calls = 0

        expect:
        definition.annotationMetadata.hasEvaluatedExpressions() == onClass

        when:
        definition.getCachedValue(Other, d -> { calls++; new Other() })
        def value = definition.getCachedValue(Other, d -> { calls++; new Other() })

        then:
        calls == 2

        when:
        def unevaluated = definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() })

        then:
        definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() }).is(unevaluated)
        !unevaluated.is(value)
        calls == 3

        cleanup:
        context.close()

        where:
        where                            | name              | onClass
        "on the class"                   | "Evaluated"       | true
        "on a constructor parameter"     | "EvaluatedMember" | false
    }

    void "the definitions of the beans of each property hand the call to the definition they wrap"() {
        given:
        ApplicationContext context = buildContext(SOURCE + '''
@EachProperty("cached.each")
export class Each {
    value = "";
}
''', ["cached.each.a.value": "a", "cached.each.b.value": "b"])
        List<BeanDefinition<?>> definitions = context.getBeanDefinitions(context.classLoader.loadClass("app.Each")).toList()
        List<BeanDefinition<?>> seen = []

        when:
        def first = definitions[0].getCachedValue(Other, d -> { seen << d; new Other() })
        def second = definitions[1].getCachedValue(Other, d -> { seen << d; new Other() })
        def unevaluated = definitions[1].getCachedUnevaluatedValue(Other, d -> { seen << d; new Other() })

        then:
        definitions.size() == 2
        definitions.every { it instanceof DelegatingBeanDefinition }
        definitions[0].getTarget().is(definitions[1].getTarget())
        second.is(first)
        !unevaluated.is(first)
        seen.size() == 2
        seen.every { it.is(definitions[0].getTarget()) }

        cleanup:
        context.close()
    }

    void "a proxy and its target keep their own values"() {
        given:
        ApplicationContext context = buildContext(SOURCE + '''
export const Advised = annotation(Around({ proxyTarget: true }));

@Singleton
@InterceptorBean(Advised)
export class AdvisedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

@Singleton
@Advised
export class Service {
    work(): string {
        return "w";
    }
}
''')
        Class<?> type = context.classLoader.loadClass("app.Service")
        BeanDefinition<?> proxy = context.getBeanDefinition(type)
        BeanDefinition<?> target = context.getProxyTargetBeanDefinition(type, null)

        expect:
        !proxy.is(target)
        !proxy.getCachedValue(Other, d -> new Other()).is(target.getCachedValue(Other, d -> new Other()))
        proxy.getCachedValue(Other, d -> new Other()).is(proxy.getCachedValue(Other, d -> new Other()))

        cleanup:
        context.close()
    }

    void "a definition keeps nothing before a context configured it, nor with an environment that keeps no revision"() {
        given:
        int calls = 0
        def ask = { BeanDefinition<?> definition ->
            calls = 0
            definition.getCachedValue(Other, d -> { calls++; new Other() })
            definition.getCachedValue(Other, d -> { calls++; new Other() })
            definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() })
            definition.getCachedUnevaluatedValue(Other, d -> { calls++; new Other() })
            calls
        }

        when: "as the build wrote it"
        BeanDefinition<?> reference = buildBeanDefinition("app", "Plain", SOURCE)

        then:
        reference instanceof BeanDefinitionReference
        ask(reference) == 4

        when: "configured without an environment"
        ((BeanContextConfigurable) reference).configure(BeanContext.build())

        then:
        ask(reference) == 2

        when: "configured with an environment that keeps no revision"
        BeanDefinition<?> other = buildBeanDefinition("app", "Plain", SOURCE)
        ((EnvironmentConfigurable) other).configure(Mock(Environment))
        ((BeanContextConfigurable) other).configure(BeanContext.build())

        then:
        ask(other) == 4
    }

    static final class Name {
        private final String value

        Name(String value) {
            this.value = value
        }

        String value() {
            return value
        }
    }

    static final class Other {
    }
}
