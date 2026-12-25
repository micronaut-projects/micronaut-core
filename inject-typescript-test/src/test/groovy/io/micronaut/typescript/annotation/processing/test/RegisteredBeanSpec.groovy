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
import io.micronaut.aop.InterceptedProxy
import io.micronaut.aop.InterceptorBean
import io.micronaut.aop.InterceptorBinding
import io.micronaut.aop.InterceptorBindingDefinitions
import io.micronaut.aop.InterceptorKind
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Executable
import io.micronaut.context.annotation.Primary
import io.micronaut.context.env.Environment
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

import java.util.function.Supplier

/**
 * The beans a visitor registers beside a class written in TypeScript.
 */
class RegisteredBeanSpec extends AbstractTypeScriptTypeElementSpec {

    private static final List<AnnotationValue<?>> BINDINGS = [InterceptorKind.AROUND, InterceptorKind.AROUND_CONSTRUCT, InterceptorKind.PRE_DESTROY, InterceptorKind.POST_CONSTRUCT]
        .collect { AnnotationValue.builder(InterceptorBinding).member("kind", it).build() }

    private static final String PRODUCES = '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Produces {
}
'''

    private static final String INTERCEPTOR = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Greeter } from "java:beside";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Mutating = annotation<{ value: string }>(Around);

@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        const name = context.stringValue(Mutating).orElse(null);
        const argument = name === null ? null : context.getParameters().get(name);
        argument?.setValue("changed");
        return context.proceed();
    }
}

@Singleton
export class Test {
    constructor(private readonly greeter: Greeter) {
    }

    hello(name: string): string {
        return this.greeter.hello(name);
    }

    plain(name: string): string {
        return this.greeter.plain(name);
    }
}
'''

    // compiled without the names of its parameters: the first is arg0
    private static final String GREETER = '''
package beside;

import io.micronaut.context.env.Environment;

public class Greeter {
    Environment environment;

    public String hello(String name) {
        return environment == null ? "no environment" : "Hello " + name;
    }

    public String plain(String name) {
        return environment == null ? "no environment" : "Hello " + name;
    }
}
'''

    private Closure<?> classVisitor = { ClassElement element, VisitorContext visiting -> }
    private Closure<?> methodVisitor = { MethodElement element, VisitorContext visiting -> }

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            TypeElementVisitor.VisitorKind getVisitorKind() {
                return TypeElementVisitor.VisitorKind.ISOLATING
            }

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                classVisitor.call(element, context)
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                methodVisitor.call(element, context)
            }
        }]
    }

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        return annotationName != "beside.SomeInterceptorBinding" ? [] : [new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return annotationName
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue annotation, VisitorContext visitorContext) {
                return BINDINGS
            }
        }]
    }

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return packageName != "another" ? [] : [new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return packageName
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> annotation, VisitorContext visitorContext) {
                return BINDINGS
            }
        }]
    }

    void "the methods and fields of a registered factory make beans"() {
        given:
        java(PRODUCES, '''
package beside;

public class Producer {
    @Produces
    public BeanA beanA = new BeanA();

    @Produces
    public BeanB beanB() {
        return new BeanB();
    }

    @Produces
    public static BeanC beanC() {
        return new BeanC();
    }

    @Produces
    public InterfaceA interfaceA() {
        return new InterfaceA() {
        };
    }

    public static class BeanA {
    }

    public static class BeanB {
    }

    public static class BeanC {
    }

    public interface InterfaceA {
    }
}
''')
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Foo") {
                def builder = element.addAssociatedBean(visiting.getClassElement("beside.Producer").get())
                builder.produceBeans(ElementQuery.ALL_METHODS.annotated { it.hasAnnotation("beside.Produces") })
                builder.produceBeans(ElementQuery.ALL_FIELDS.annotated { it.hasAnnotation("beside.Produces") })
            }
        }
        ApplicationContext context = buildContext('''
import { Prototype } from "java:io.micronaut.context.annotation";

@Prototype
export class Foo {
}
''')

        expect:
        ["BeanA", "BeanB", "BeanC", "InterfaceA"].every {
            Class<?> type = context.classLoader.loadClass("beside.Producer\$" + it)
            type.isInstance(context.getBean(type))
        }

        cleanup:
        context?.close()
    }

    void "a bean of a registered factory is a lazy proxy"() {
        given:
        java(PRODUCES, '''
package beside;

public class LazyProducer {
    public static int created;

    @Produces
    public Produced produced() {
        created++;
        return new Produced();
    }

    public static class Produced {
        public String ping() {
            return "pong";
        }
    }
}
''')
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Foo") {
                element.addAssociatedBean(visiting.getClassElement("beside.LazyProducer").get())
                    .produceBeans(ElementQuery.ALL_METHODS.annotated { it.hasAnnotation("beside.Produces") }) { builder ->
                        builder.intercept(AnnotationValue.builder(Around).member("proxyTarget", true).member("lazy", true).build())
                    }
            }
        }
        ApplicationContext context = buildContext('''
import { Prototype } from "java:io.micronaut.context.annotation";

@Prototype
export class Foo {
}
''')
        Class<?> producer = context.classLoader.loadClass("beside.LazyProducer")

        when:
        def bean = context.getBean(context.classLoader.loadClass('beside.LazyProducer$Produced'))

        then:
        bean instanceof InterceptedProxy
        producer.created == 0
        bean.ping() == "pong"
        producer.created == 1

        cleanup:
        context?.close()
    }

    void "a factory is registered twice, with qualifiers, annotations and values of its parameters"() {
        given:
        java(PRODUCES, '''
package beside;

public class OtherProducer {
    @Produces
    public BeanA beanA(String name) {
        return new BeanA(name);
    }

    public static class BeanA {
        private final String name;

        public BeanA(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }
}
''')
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Foo") {
                def producer = visiting.getClassElement("beside.OtherProducer").get()
                def query = ElementQuery.ALL_METHODS.annotated { it.hasAnnotation("beside.Produces") }
                element.addAssociatedBean(producer).qualifier(AnnotationValue.builder(Primary).build()).produceBeans(query) { builder ->
                    builder.annotate("test.Foo")
                    builder.withParameters { it[0].injectValue("primary") }.qualifier(AnnotationValue.builder(Primary).build())
                }
                element.addAssociatedBean(producer).qualifier("other").produceBeans(query) { builder ->
                    builder.annotate("test.Bar")
                    builder.withParameters { it[0].injectValue("other") }.qualifier("other")
                }
            }
        }
        ApplicationContext context = buildContext('''
import { Prototype } from "java:io.micronaut.context.annotation";

@Prototype
export class Foo {
}
''')
        Class<?> type = context.classLoader.loadClass('beside.OtherProducer$BeanA')

        expect:
        context.getBean(type).name == "primary"
        context.getBean(type, Qualifiers.byName("other")).name == "other"
        context.getBeanDefinition(type).hasAnnotation("test.Foo")
        context.getBeanDefinition(type).hasAnnotation(Primary)
        !context.getBeanDefinition(type, Qualifiers.byName("other")).hasAnnotation("test.Foo")
        context.getBeanDefinition(type, Qualifiers.byName("other")).hasAnnotation("test.Bar")

        cleanup:
        context?.close()
    }

    void "the fields of a registered Java type are injected, with a bean written in TypeScript"() {
        given:
        java('''
package beside;

public interface Dependency {
}
''', '''
package beside;

import jakarta.inject.Inject;

public class Holder {
    @Inject
    public Dependency publicDependency;

    @Inject
    Dependency packageDependency;
}
''')
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Test") {
                element.addAssociatedBean(visiting.getClassElement("beside.Holder").get()).qualifier("built").inject()
            }
        }
        ApplicationContext context = buildContext('''
import type { Dependency } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
}

@Singleton
export class Other implements Dependency {
}
''')
        def holder = context.getBean(context.classLoader.loadClass("beside.Holder"), Qualifiers.byName("built"))

        expect:
        holder.publicDependency.is(getBean(context, "app.Other"))
        holder.packageDependency.is(holder.publicDependency)

        cleanup:
        context?.close()
    }

    void "advice written in TypeScript runs around a method of a registered type"() {
        given:
        java(GREETER)
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Test") {
                element.addAssociatedBean(visiting.getClassElement("beside.Greeter").get())
                    .withFields(ElementQuery.ALL_FIELDS.typed { it.isAssignable(Environment) }) { it.inject() }
                    .withMethods(ElementQuery.ALL_METHODS.named { it == "hello" }) { it.intercept(AnnotationValue.builder("app.Mutating").value("arg0").build()) }
            }
        }
        ApplicationContext context = buildContext(INTERCEPTOR)

        expect:
        getBean(context, "app.Test").hello("john") == "Hello changed"
        getBean(context, "app.Test").plain("john") == "Hello john"

        cleanup:
        context?.close()
    }

    void "advice written in TypeScript runs around a registered type"() {
        given:
        java(GREETER)
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Test") {
                element.addAssociatedBean(visiting.getClassElement("beside.Greeter").get()).intercept(AnnotationValue.builder("app.Mutating").value("arg0").build())
                    .withFields(ElementQuery.ALL_FIELDS.typed { it.isAssignable(Environment) }) { it.inject() }
            }
        }
        ApplicationContext context = buildContext(INTERCEPTOR)

        expect:
        getBean(context, "app.Test").hello("john") == "Hello changed"
        getBean(context, "app.Test").plain("john") == "Hello changed"

        cleanup:
        context?.close()
    }

    void "the methods of a registered type are executable methods that are processed on startup"() {
        given:
        java('''
package beside;

public class Scheduled {
    String scheduleMe() {
        return "good";
    }

    String scheduleAnother(String one, String two) {
        return "good " + one + " " + two;
    }
}
''')
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.hasAnnotation(AnnotationUtil.SINGLETON)) {
                element.addAssociatedBean(visiting.getClassElement("beside.Scheduled").get())
                    .withMethods(ElementQuery.ALL_METHODS.onlyInstance().onlyDeclared()) { it.executable(true) }
            }
        }
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Foo {
}
''')
        def definition = getBeanDefinition(context, "beside.Scheduled")
        def bean = getBean(context, "beside.Scheduled")

        expect:
        definition.requiresMethodProcessing()
        definition.getRequiredMethod("scheduleMe").invoke(bean) == "good"
        definition.getRequiredMethod("scheduleAnother", String, String).invoke(bean, "1", "2") == "good 1 2"

        cleanup:
        context?.close()
    }

    void "the type arguments given for a super type of the bean type are on the definition"() {
        given:
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Any") {
                element.addAssociatedBean(element).typeArgumentsForType(visiting.getClassElement(Supplier).get(), visiting.getClassElement(String).get())
            }
        }
        ApplicationContext context = buildContext('''
import type { Supplier } from "java:java.util.function";

export class Any implements Supplier<any> {
    get(): any {
        return "raw";
    }
}
''')

        expect:
        getBeanDefinition(context, "app.Any").getTypeArguments(Supplier)*.type == [String]
        getBean(context, "app.Any").get() == "raw"

        cleanup:
        context?.close()
    }

    void "a class written in TypeScript is registered, with a qualifier, and advice around it"() {
        given:
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (element.name == "app.Trigger") {
                element.addAssociatedBean(visiting.getClassElement("app.Engine").get()).qualifier("registered")
                    .withParameters { it[0].injectValue("V8") }
                    .withMethods(ElementQuery.ALL_METHODS.named { it == "start" }) { it.executable() }
            }
        }
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Trigger {
}

export class Engine {
    constructor(private readonly kind: string) {
    }

    start(): string {
        return `${this.kind} started`;
    }
}
''')
        Class<?> type = context.classLoader.loadClass("app.Engine")
        def engine = context.getBean(type, Qualifiers.byName("registered"))

        expect:
        engine.start() == "V8 started"
        eventLoops(context).loops().every { loop -> loop.submit { engine.start() }.get() == "V8 started" }
        context.getBeanDefinition(type, Qualifiers.byName("registered")).getRequiredMethod("start").invoke(engine) == "V8 started"

        cleanup:
        context?.close()
    }

    void "an interceptor is registered for a method of a TypeScript class, where #annotation is on #where"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface SomeInterceptor {
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface SomeInterceptorBinding {
}
''', '''
package another;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface AnotherInterceptorBinding {
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@SomeInterceptorBinding
public @interface Monitored {
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@another.AnotherInterceptorBinding
public @interface MonitoredToo {
}
''', '''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface AroundInvoke {
}
''', '''
package beside;

public interface CustomInvocationContext {
    Object proceed();
}
''', '''
package beside;

public interface BeanWithStaticCreator {
}
''', '''
package beside;

public class TestBeanWithStaticCreator implements BeanWithStaticCreator {
    private TestBeanWithStaticCreator() {
    }

    public static TestBeanWithStaticCreator create() {
        return new TestBeanWithStaticCreator();
    }
}
''', '''
package beside;

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.env.Environment;
import io.micronaut.inject.ExecutableMethod;
import java.util.function.Supplier;

public class InterceptorAdapter<T> implements MethodInterceptor<Object, Object>, Supplier<T> {
    public final BeanRegistration<T> registration;
    public Environment accessibleEnv;
    private final ExecutableMethod<T, Object> proceedMethod;
    private Environment fromMethod;
    private String valFromMethod;

    public InterceptorAdapter(BeanRegistration<T> registration, String methodName) {
        this.registration = registration;
        this.proceedMethod = registration.getBeanDefinition().getRequiredMethod(methodName, CustomInvocationContext.class);
    }

    public void testMethod(Environment environment, String val) {
        this.fromMethod = environment;
        this.valFromMethod = val;
    }

    public Environment getFromMethod() {
        return fromMethod;
    }

    public String getValFromMethod() {
        return valFromMethod;
    }

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return proceedMethod.invoke(registration.getBean(), (CustomInvocationContext) context::proceed);
    }

    @Override
    public T get() {
        return registration.bean();
    }
}
''')
        ClassElement interceptor = null
        Set<String> bindings = []
        classVisitor = { ClassElement element, VisitorContext visiting ->
            if (!element.hasAnnotation("beside.SomeInterceptor")) {
                return
            }
            bindings = new HashSet<>(element.getAnnotationNamesByStereotype(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS))
            element.removeStereotype(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS)
            element.removeAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS)
            element.annotate(Bean)
            def created = visiting.getClassElement("beside.TestBeanWithStaticCreator").get()
            element.addAssociatedBean(created)
                .typed(visiting.getClassElement("beside.BeanWithStaticCreator").get())
                .createWith(created.getEnclosedElement(ElementQuery.ALL_METHODS.onlyDeclared().modifiers { it.contains(ElementModifier.STATIC) }.onlyAccessible(element).typed { it == created }).get())
            interceptor = element
        }
        methodVisitor = { MethodElement element, VisitorContext visiting ->
            if (!element.hasAnnotation("beside.AroundInvoke")) {
                return
            }
            element.annotate(Executable)
            element.addAssociatedBean(visiting.getClassElement("beside.InterceptorAdapter").get())
                .annotate(InterceptorBean)
                .annotate(InterceptorBindingDefinitions) { builder ->
                    builder.values(bindings.collect { AnnotationValue.builder(InterceptorBinding).value(it).member("kind", InterceptorKind.AROUND).build() } as AnnotationValue[])
                }
                .typeArguments(interceptor)
                .typeArgumentsForType(visiting.getClassElement(Supplier).get(), interceptor)
                .qualifier("test")
                .withParameters {
                    it[0].typeArguments(interceptor)
                    it[1].injectValue(element.name)
                }
                .withMethods(ElementQuery.ALL_METHODS.named { it == "testMethod" }) { method ->
                    method.inject().withParameters { it[1].injectValue("test") }
                }
                .withFields(ElementQuery.ALL_FIELDS.typed { it.isAssignable(Environment) }) { it.inject() }
        }
        ApplicationContext context = buildContext("""
import { AroundInvoke, $annotation, SomeInterceptor } from "java:beside";
import type { CustomInvocationContext } from "java:beside";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";

@SomeInterceptor
@$annotation
@OneObject
export class Test {
    private invoked = false;

    @AroundInvoke
    invoke(context: CustomInvocationContext): any {
        this.invoked = true;
        return context.proceed();
    }

    isInvoked(): boolean {
        return this.invoked;
    }
}

@Singleton
${where == "the type" ? "@" + annotation : ""}
export class SomeBean {
    ${where == "a method" ? "@" + annotation : ""}
    test(): string {
        return "tested";
    }
}
""")

        when:
        def someBean = getBean(context, "app.SomeBean")
        def adapter = getBean(context, "beside.InterceptorAdapter")

        then:
        someBean instanceof Intercepted
        adapter.accessibleEnv
        adapter.valFromMethod == "test"
        adapter.fromMethod
        !adapter.registration.bean.isInvoked()

        when:
        def result = someBean.test()

        then: "the method of the class written in TypeScript ran around the call"
        result == "tested"
        adapter.registration.bean.isInvoked()

        and: "a bean of a static method, by the type it exposes"
        getBean(context, "beside.BeanWithStaticCreator")
        getBeanDefinition(context, "beside.InterceptorAdapter").getTypeArguments(Supplier).first().type.name == "app.Test"

        when: "and not by its own"
        getBean(context, "beside.TestBeanWithStaticCreator")

        then:
        thrown(NoSuchBeanException)

        cleanup:
        context?.close()

        where:
        annotation     | where
        "Monitored"    | "a method"
        "Monitored"    | "the type"
        "MonitoredToo" | "the type"
        "MonitoredToo" | "a method"
    }
}
