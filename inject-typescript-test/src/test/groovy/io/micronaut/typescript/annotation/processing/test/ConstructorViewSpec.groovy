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

import io.micronaut.aop.Intercepted
import io.micronaut.aop.InterceptorBinding
import io.micronaut.aop.InterceptorKind
import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.ParameterElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import jakarta.validation.ConstraintViolationException

/**
 * What a constructor interceptor is told of the constructor of a TypeScript bean, and constraints of its parameters.
 */
class ConstructorViewSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, AroundConstruct, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { ConstructorInterceptor, ConstructorInvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Factory } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";
'''

    private final Recorder recorder = new Recorder()
    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:]) {
        ApplicationContext context = buildContext(source, properties)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    void "what an interceptor is told of the construction of a #what"() {
        given:
        java('''
package capturing;

import io.micronaut.aop.*;
import io.micronaut.core.type.Argument;
import java.lang.reflect.Constructor;
import java.util.*;

public class Capturing implements ConstructorInterceptor<Object> {
    public Class<?> declaringType;
    public Class<?> constructorDeclaringType;
    public List<String> argumentNames;
    public List<Class<?>> argumentTypes;
    public Object[] parameterValues;
    public String description;
    public Constructor<?> target;
    public boolean instantiates;

    @Override
    public Object intercept(ConstructorInvocationContext<Object> context) {
        declaringType = context.getDeclaringType();
        constructorDeclaringType = context.getConstructor().getDeclaringBeanType();
        argumentNames = Arrays.stream(context.getArguments()).map(Argument::getName).toList();
        argumentTypes = Arrays.stream(context.getArguments()).<Class<?>>map(Argument::getType).toList();
        parameterValues = context.getParameterValues();
        description = context.getConstructor().getDescription();
        target = context.getConstructor().getTargetConstructor();
        return instantiates ? context.getConstructor().instantiate(context.getParameterValues()) : context.proceed();
    }
}
''', '''
package capturing;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@AroundConstruct
public @interface Captured {
}
''', '''
package capturing;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Around
@AroundConstruct
public @interface Advised {
}
''', '''
package capturing;

import io.micronaut.aop.*;
import jakarta.inject.Singleton;

@Singleton
@InterceptorBinding(value = Captured.class, kind = InterceptorKind.AROUND_CONSTRUCT)
public class CapturingInterceptor extends Capturing {
}
''', '''
package capturing;

import io.micronaut.aop.*;
import jakarta.inject.Singleton;

@Singleton
@InterceptorBinding(value = Advised.class, kind = InterceptorKind.AROUND_CONSTRUCT)
public class AdvisedInterceptor extends Capturing {
}
''')
        ApplicationContext context = contextOf(IMPORTS + """
import { Advised, Captured } from "java:capturing";

@Singleton
export class Alpha {
}

@Singleton
export class Beta {
}

@Singleton
$advice
export class MyBean {
    constructor($parameters) {
    }

    work(): string {
        return "done";
    }
}

@Factory
export class Products {
    @Singleton
    $advice
    product($made): Product {
        return new Product();
    }
}

export class Product {
    work(): string {
        return "done";
    }
}
""")
        def interceptor = context.getBean(context.classLoader.loadClass(advice == "@Captured" ? "capturing.CapturingInterceptor" : "capturing.AdvisedInterceptor"))
        interceptor.instantiates = instantiates
        Class<?> type = context.classLoader.loadClass("app.MyBean")
        Class<?> alpha = context.classLoader.loadClass("app.Alpha")
        Class<?> beta = context.classLoader.loadClass("app.Beta")
        List<Class<?>> types = parameters ? [alpha, beta] : []

        when:
        def bean = context.getBean(type)

        then: "the constructor of the class, and not that of a proxy"
        (bean instanceof Intercepted) == (advice == "@Advised")
        bean.work() == "done"
        interceptor.declaringType == type
        interceptor.constructorDeclaringType == type
        interceptor.argumentNames == (parameters ? ["alpha", "beta"] : [])
        interceptor.argumentTypes == types
        interceptor.parameterValues*.class == types
        interceptor.description == (parameters ? "MyBean(Alpha alpha,Beta beta)" : "MyBean()")
        interceptor.target == type.getDeclaredConstructor(types as Class[])

        when: "a factory makes the bean"
        interceptor.instantiates = false
        def product = context.getBean(context.classLoader.loadClass("app.Product"))

        then: "there is no constructor to name"
        product.work() == "done"
        interceptor.target == null
        interceptor.argumentTypes == (made ? [alpha] : [])

        cleanup:
        context.close()

        where:
        what                                                | advice     | parameters                 | made           | instantiates
        "bean without a proxy"                              | "@Captured"         | "alpha: Alpha, beta: Beta" | "alpha: Alpha" | false
        "bean with advice"                                  | "@Advised" | "alpha: Alpha, beta: Beta" | ""             | false
        "bean with advice and no parameters"                | "@Advised" | ""                         | ""             | false
        "bean the interceptor instantiates itself"          | "@Captured"         | "alpha: Alpha, beta: Beta" | ""             | true
        "bean with advice the interceptor instantiates itself" | "@Advised" | "alpha: Alpha, beta: Beta" | ""          | true
    }

    void "constraints of constructor parameters that a visitor binds advice for: #what"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitConstructor(ConstructorElement element, VisitorContext visitorContext) {
                if (element.parameters.any { ParameterElement p -> p.hasStereotype("jakarta.validation.Constraint") }) {
                    element.annotate("app.ValidatedConstructor")
                }
            }
        }]
        ApplicationContext context = contextOf(IMPORTS + """
import { Size } from "java:jakarta.validation.constraints";
import { ConstraintViolationException } from "java:jakarta.validation";
import { HashSet } from "java:java.util";

export const ValidatedConstructor = annotation(AroundConstruct);
export const Traced = annotation(Around);

@Singleton
@InterceptorBinding({ value: ValidatedConstructor, kind: InterceptorKind.AROUND_CONSTRUCT })
export class ValidatingInterceptor implements ConstructorInterceptor.Required<any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record("validated " + context.getDeclaringType().getSimpleName());
        const values = context.getParameterValues();
        context.getArguments().forEach((argument: any, i: number) => {
            const min = argument.getAnnotationMetadata().intValue(Size, "min").orElse(-1);
            if (min >= 0 && values[i].length < min) {
                throw new ConstraintViolationException(argument.getName() + ": size must be at least " + min, new HashSet<any>());
            }
        });
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(Traced)
export class TraceInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

@Singleton
export class Venue {
}

@Factory
export class Titles {
    @Singleton
    title(): string {
        return "$title";
    }
}

@Singleton
$advice
@OneObject
export class Event {
    constructor($parameter) {
        $body
    }

    work(): string {
        return "done";
    }
}
""")
        def event = null
        Throwable failure = null

        when:
        try {
            event = getBean(context, "app.Event")
        } catch (Exception e) {
            failure = e
        }

        then:
        recorded() == validated
        violation == null ? event?.work() == "done" || failure instanceof BeanInstantiationException
            : failure instanceof ConstraintViolationException && failure.message == violation
        violation != null || (failure == null) == body.empty
        failure == null || !body || failure.message.contains("bad constructor")
        event == null || (event instanceof Intercepted) == !advice.empty

        cleanup:
        context.close()

        where:
        what                             | advice    | title           | parameter                                    | body                                | validated           | violation
        "broken"                         | ""        | "Hi"            | "@Size({ min: 5 }) private readonly t: string" | ""                                | ["validated Event"] | "t: size must be at least 5"
        "kept"                           | ""        | "Release party" | "@Size({ min: 5 }) private readonly t: string" | ""                                | ["validated Event"] | null
        "none"                           | ""        | "Hi"            | "private readonly venue: Venue"                | ""                                | []                  | null
        "broken, with advice"            | "@Traced" | "Hi"            | "@Size({ min: 5 }) private readonly t: string" | ""                                | ["validated Event"] | "t: size must be at least 5"
        "kept, with advice"              | "@Traced" | "Release party" | "@Size({ min: 5 }) private readonly t: string" | ""                                | ["validated Event"] | null
        "kept, and the constructor throws" | ""      | "Release party" | "@Size({ min: 5 }) private readonly t: string" | 'throw new Error("bad constructor");' | ["validated Event"] | null
    }
}
