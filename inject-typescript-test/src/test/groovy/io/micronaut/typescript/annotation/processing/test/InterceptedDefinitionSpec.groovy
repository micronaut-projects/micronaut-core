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

import io.micronaut.aop.InterceptorRegistry
import io.micronaut.aop.chain.InterceptorCandidateResolver
import io.micronaut.context.ApplicationContext
import io.micronaut.context.DefaultBeanResolutionContext
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.beans.BeanConstructor
import io.micronaut.core.type.Argument
import io.micronaut.inject.BeanDefinition

/**
 * The definition of a TypeScript bean that an interceptor of its construction, or of the methods Micronaut calls as
 * it creates and destroys the bean, reaches from the invocation, and what is kept on that definition. The
 * interceptors are TypeScript, and hand the definition to a Java bean that keeps a value on it.
 */
class InterceptedDefinitionSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, AroundConstruct, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { ConstructorInterceptor, ConstructorInvocationContext, Interceptor, InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { EachProperty, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Definitions } from "java:kept";
import { annotation } from "micronaut";

export const Tracked = annotation(InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }), InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY }));
export const Built = annotation(AroundConstruct);
export const Watched = annotation(Around, InterceptorBinding({ kind: InterceptorKind.AROUND }));

@Singleton
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.POST_CONSTRUCT })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.PRE_DESTROY })
export class TrackingInterceptor implements Interceptor.Required<any, any> {
    constructor(private readonly definitions: Definitions) {
    }

    intercept(context: InvocationContext<any, any>): any {
        this.definitions.seen((context as MethodInvocationContext<any, any>).findBeanDefinition().orElseThrow());
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(Built)
export class BuildingInterceptor implements ConstructorInterceptor.Required<any> {
    constructor(private readonly definitions: Definitions) {
    }

    intercept(context: ConstructorInvocationContext<any>): any {
        this.definitions.seen(context.findBeanDefinition().orElseThrow());
        return context.proceed();
    }
}

@Singleton
@InterceptorBinding({ value: Watched, kind: InterceptorKind.AROUND })
export class WatchingInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly definitions: Definitions) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.definitions.known(context.findBeanDefinition().isPresent());
        return context.proceed();
    }
}
'''

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:]) {
        java('''
package kept;

import io.micronaut.inject.BeanDefinition;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.List;

@Singleton
public class Definitions {
    public final List<BeanDefinition<?>> seen = new ArrayList<>();
    public final List<Object> plans = new ArrayList<>();
    public final List<Boolean> known = new ArrayList<>();
    public int computed;

    public void seen(BeanDefinition<?> definition) {
        seen.add(definition);
        plans.add(definition.getCachedValue(Plan.class, d -> {
            computed++;
            return new Plan(d.getBeanType().getSimpleName());
        }));
    }

    public void known(boolean present) {
        known.add(present);
    }

    public record Plan(String name) {
    }
}
''')
        return buildContext(IMPORTS + source, properties)
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    private static def definitions(ApplicationContext context) {
        return context.getBean(context.classLoader.loadClass("kept.Definitions"))
    }

    void "a lifecycle interceptor keeps what it derives for the event on the intercepted definition"() {
        given:
        ApplicationContext context = contextOf('''
@Prototype
@Tracked
export class Job {
    @PostConstruct
    init(): void {
    }

    @PreDestroy
    destroy(): void {
    }
}
''')
        Class<?> job = type(context, "Job")
        def definitions = definitions(context)

        when:
        def first = context.getBean(job)
        context.getBean(job)
        context.destroyBean(first)

        then:
        definitions.seen.size() == 3
        definitions.seen.every { it.is(context.getBeanDefinition(job)) }
        definitions.computed == 1
        definitions.plans.every { it.is(definitions.plans[0]) }
        definitions.plans[0].name() == "Job"

        cleanup:
        context.close()
    }

    void "an around advice invocation does not know the definition of the proxied bean"() {
        given:
        ApplicationContext context = contextOf('''
@Singleton
@Watched
export class Job {
    work(): string {
        return "w";
    }
}
''')

        when:
        def result = context.getBean(type(context, "Job")).work()

        then:
        result == "w"
        definitions(context).known == [false]

        cleanup:
        context.close()
    }

    void "a constructor interceptor reaches the definition of the bean it constructs"() {
        given:
        ApplicationContext context = contextOf('''
@Prototype
@Built
export class Job {
}
''')
        Class<?> job = type(context, "Job")
        def definitions = definitions(context)

        when:
        context.getBean(job)
        context.getBean(job)

        then:
        definitions.seen.size() == 2
        definitions.seen.every { it.is(context.getBeanDefinition(job)) }
        definitions.computed == 1

        cleanup:
        context.close()
    }

    void "a lifecycle interceptor of a bean of each property reaches the definition the wrappers share"() {
        given:
        ApplicationContext context = contextOf('''
@EachProperty("tracked")
@Tracked
export class Each {
    value = "";

    @PostConstruct
    init(): void {
    }
}
''', ["tracked.a.value": "a", "tracked.b.value": "b"])
        Class<?> each = type(context, "Each")
        def definitions = definitions(context)

        when:
        context.getBeansOfType(each)

        then:
        definitions.seen.size() == 2
        definitions.seen[0].is(definitions.seen[1])
        context.getBeanDefinitions(each).every { it.getTarget().is(definitions.seen[0]) }

        cleanup:
        context.close()
    }

    void "the bindings of the interceptors of a prototype are worked out once for all its creations"() {
        given: "what the resolver of the interceptors keeps on a definition"
        Class<?> lifecycleBinding = Class.forName(InterceptorCandidateResolver.name + '$LifecycleBinding')
        Class<?> constructorBinding = Class.forName(InterceptorCandidateResolver.name + '$ConstructorBinding')
        ApplicationContext context = contextOf('''
@Prototype
@Tracked
export class Job {
    @PostConstruct
    init(): void {
    }
}

@Prototype
@Built
export class Made {
}
''')
        Class<?> job = type(context, "Job")
        Class<?> made = type(context, "Made")
        BeanDefinition<?> definition = context.getBeanDefinition(job)
        BeanDefinition<?> madeDefinition = context.getBeanDefinition(made)

        when:
        context.getBean(job)
        def lifecycle = definition.getCachedUnevaluatedValue(lifecycleBinding, d -> null)
        context.getBean(job)

        then:
        definitions(context).seen == [definition, definition]
        lifecycle != null
        definition.getCachedUnevaluatedValue(lifecycleBinding, d -> null).is(lifecycle)

        when: "the interceptors of a constructor are asked for where the bean definition was not given them"
        def resolver = new InterceptorCandidateResolver(context.getBean(InterceptorRegistry))
        def resolutionContext = new DefaultBeanResolutionContext(context, madeDefinition)
        BeanConstructor beanConstructor = [
            getAnnotationMetadata: { -> AnnotationMetadata.EMPTY_METADATA },
            getDeclaringBeanType : { -> made },
            getArguments         : { -> Argument.ZERO_ARGUMENTS }
        ] as BeanConstructor
        def candidates = resolver.resolveConstructorCandidates(resolutionContext, madeDefinition, beanConstructor)
        def constructor = madeDefinition.getCachedUnevaluatedValue(constructorBinding, d -> null)
        resolver.resolveConstructorCandidates(resolutionContext, madeDefinition, beanConstructor)
        context.getBean(made)

        then:
        candidates.size() == 1
        constructor != null
        madeDefinition.getCachedUnevaluatedValue(constructorBinding, d -> null).is(constructor)
        definitions(context).seen == [definition, definition, madeDefinition]

        cleanup:
        resolutionContext?.close()
        context.close()
    }
}
