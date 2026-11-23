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
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Prototype
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.naming.Named
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.beans.BeanElementBuilder
import io.micronaut.inject.processing.ProcessingException
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * What visitors and mappers change of TypeScript declarations, the beans and the files they add, and the visitors of beans.
 */
class VisitorChangeSpec extends AbstractTypeScriptTypeElementSpec {

    private List<TypeElementVisitor> visitors = []
    private AnnotationMapper<?> mapper

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mapper != null && annotationName == ((NamedAnnotationMapper) mapper).name ? [mapper] : []
    }

    private static TypeElementVisitor visitor(Map<String, Closure> steps) {
        return new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext context) {
                steps.start?.call(context)
            }

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                steps.visitClass?.call(element, context)
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                steps.visitMethod?.call(element, context)
            }

            @Override
            void finishCompilation(VisitorContext context) {
                steps.finishCompilation?.call(context)
            }

            @Override
            void finish(VisitorContext context) {
                steps.finish?.call(context)
            }
        }
    }

    def cleanup() {
        SeenBeanVisitor.reset(false)
    }

    void "what a visitor adds to a method is part of its definition, and it reads the defaults of an annotation"() {
        given:
        String read = null
        visitors = [visitor(visitMethod: { MethodElement element, VisitorContext context ->
                if (element.hasAnnotation("app.SomeAnn")) {
                    element.annotate("my.custom.Annotation")
                    read = element.findAnnotation("app.SomeAnn").get().getRequiredValue("someValue", String)
                }
            })]
        def definition = buildBeanDefinition("app", "TestListener", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Bindable
class SomeMembers {
    someValue?: string = "OK";
}
export const SomeAnn = annotation(SomeMembers);

@Singleton
export class TestListener {
    @SomeAnn
    @Executable
    receive(v: string): void {
    }
}
''')

        expect:
        definition.findMethod("receive", String).get().hasAnnotation("my.custom.Annotation")
        read == "OK"
    }

    void "a change of a parameter of an inherited method is seen through the subclass"() {
        given:
        boolean first = false
        String owner = null
        List<String> annotations = null
        boolean baseVisited = false
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                if (element.name == "app.MutationBase") {
                    def parameter = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("inherited")).get().parameters[0]
                    parameter.removeAnnotation("jakarta.inject.Named")
                    parameter.annotate("test.Added")
                    baseVisited = true
                } else if (element.name == "app.MutationSub") {
                    first = baseVisited
                    def method = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("inherited")).get()
                    owner = method.owningType.name
                    annotations = method.parameters[0].annotationNames as List
                }
            })]
        def definition = buildBeanDefinition("app", "MutationSub", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";

export class MutationBase {
    @Executable
    inherited(@Named("marker") value: string): void {
    }
}

@Singleton
export class MutationSub extends MutationBase {
}
''')
        def argument = definition.findPossibleMethods("inherited").findAny().get().arguments[0]

        expect:
        first
        owner == "app.MutationSub"
        annotations.contains("test.Added")
        !annotations.contains("jakarta.inject.Named")
        argument.annotationMetadata.hasAnnotation("test.Added")
        !argument.annotationMetadata.hasAnnotation("jakarta.inject.Named")
    }

    void "what a visitor adds is seen by whoever looks the declaration up later"() {
        given:
        List<String> events = []
        Closure<String> read = { VisitorContext context ->
            ClassElement target = context.getClassElement("app.RoundTarget").get()
            MethodElement foo = target.getEnclosedElement(ElementQuery.ALL_METHODS.named("foo")).get()
            FieldElement field = target.getEnclosedElement(ElementQuery.ALL_FIELDS.named("count")).get()
            MethodElement constructor = target.primaryConstructor.get()
            return [target, foo, foo.parameters[0], field, constructor, constructor.parameters[0]].collect { it.hasDeclaredAnnotation("test.Added") }.toString()
        }
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                if (element.name == "app.RoundTarget") {
                    MethodElement foo = element.getEnclosedElement(ElementQuery.ALL_METHODS.named("foo")).get()
                    MethodElement constructor = element.primaryConstructor.get()
                    [element, foo, foo.parameters[0], element.getEnclosedElement(ElementQuery.ALL_FIELDS.named("count")).get(), constructor,
                        constructor.parameters[0]].each { it.annotate("test.Added") }
                    events << "first " + read(context)
                } else if (element.name == "app.RoundLater") {
                    events << "later " + read(context)
                }
            }, finish: { VisitorContext context ->
                events << "finish " + read(context)
            })]
        buildOutput("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class RoundTarget {
    count: int = 0;

    constructor(readonly name: string) {
    }

    foo(value: string): string {
        return value;
    }
}

@Singleton
export class RoundLater {
}
''')

        expect:
        events == ["first", "later", "finish"].collect { it + " [true, true, true, true, true, true]" }
    }

    void "a visitor of beans is told of a bean of a class and of one a factory makes, leaves one out and adds one"() {
        given:
        SeenBeanVisitor.reset(true)
        ApplicationContext context = buildContext(["seen/beans.ts": '''
import { Prototype } from "java:io.micronaut.context.annotation";
import type { Environment } from "java:io.micronaut.context.env";
import type { ConversionService } from "java:io.micronaut.core.convert";
import { Inject, Named } from "java:jakarta.inject";
import { Runnable } from "java:java.lang";

@Prototype
@Named("blah")
export class Test implements Runnable {
    @Inject
    private conversion!: ConversionService;

    private environment: Environment | null = null;

    @Inject
    setEnvironment(environment: Environment): void {
        this.environment = environment;
    }

    run(): void {
        this.conversion.toString();
    }
}

@Prototype
export class Excluded {
}
'''])

        expect:
        SeenBeanVisitor.started
        SeenBeanVisitor.finished
        SeenBeanVisitor.seen.scope.get() == Prototype.name
        SeenBeanVisitor.seen.qualifiers.size() == 1
        SeenBeanVisitor.injectionPoints - "micronautFieldsInjected" == ["conversion", "setEnvironment"] as Set
        SeenBeanVisitor.seen.declaringClass.name == "seen.Test"
        SeenBeanVisitor.seen.producingElement.name == "seen.Test"
        SeenBeanVisitor.beanTypes.containsAll(["seen.Test", "java.lang.Runnable"])
        getBean(context, "seen.Test") != null
        context.getBean(String) == "test"
        !context.containsBean(context.classLoader.loadClass("seen.Excluded"))

        when:
        SeenBeanVisitor.reset(true)
        buildStubSources("seen", '''
import { Bean, Factory, Prototype } from "java:io.micronaut.context.annotation";
import { Runnable } from "java:java.lang";

export class Product {
}

@Factory
export class TestFactory implements Runnable {
    @Bean
    @Prototype
    product(): Product {
        return new Product();
    }

    run(): void {
    }
}
''')

        then:
        SeenBeanVisitor.seen.scope.get() == Prototype.name
        SeenBeanVisitor.seen.qualifiers.size() == 0
        SeenBeanVisitor.seen.injectionPoints.size() == 0
        SeenBeanVisitor.seen.declaringClass.name == "seen.TestFactory"
        SeenBeanVisitor.seen.producingElement.name == "product"
        SeenBeanVisitor.beanTypes.contains("seen.Product")

        cleanup:
        context.close()
    }

    void "a bean that is registered as the compilation finishes is written, once for the classes of it"() {
        given:
        java('''
package records;

public class RegisteredRecord {
}
''')
        List<String> compiled = []
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                if (element.simpleName.startsWith("Compiled")) {
                    compiled << element.name
                }
            }, finishCompilation: { VisitorContext context ->
                ClassElement[] originating = compiled.collect { context.getClassElement(it).get() }
                context.registerBean(context.getRequiredClassElement("records.RegisteredRecord", context.elementAnnotationMetadataFactory), originating)
                    .qualifier("compilation")
                    .annotate(AnnotationValue.builder("test.Recorded").member("classes", compiled as String[]).build())
            })]
        ApplicationContext beans = buildContext('''
export class CompiledFirst {
    run(): void {
    }
}

export class CompiledSecond {
    run(): void {
    }
}
''')
        Class<?> record = beans.classLoader.loadClass("records.RegisteredRecord")
        def definitions = beans.getBeanDefinitions(record, Qualifiers.byName("compilation"))

        expect:
        definitions.size() == 1
        definitions[0].stringValues("test.Recorded", "classes") as List == ["app.CompiledFirst", "app.CompiledSecond"]
        beans.getBeansOfType(record, Qualifiers.byName("compilation")).size() == 1

        cleanup:
        beans.close()
    }

    void "a visitor that fails as the compilation finishes fails it, whether it reports or throws"() {
        given:
        ClassElement failing = null
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                failing = element
            }, finishCompilation: { VisitorContext context ->
                if (throwing) {
                    throw new IllegalStateException("thrown for " + failing.name)
                }
                context.fail("reported for " + failing.name, failing)
            })]

        expect:
        buildErrors("app", "export class Failing {\n}\n").any { it.contains(message) }

        where:
        throwing | message
        true     | "thrown for app.Failing"
        false    | "reported for app.Failing"
    }

    void "the methods of a class a visitor makes a bean produce beans"() {
        given:
        java('''
package producers;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface ProducesChild {
}
''')
        ClassElement application = null
        Closure<Void> importModule = { ClassElement element, ClassElement module ->
            BeanElementBuilder builder = element.addAssociatedBean(module)
            builder.createWith(module.primaryConstructor.get())
            def producers = ElementQuery.ALL_METHODS.annotated { it.hasAnnotation("producers.ProducesChild") }.onlyDeclared().onlyConcrete()
            builder.produceBeans(producers) { BeanElementBuilder child ->
                child.typed(((MethodElement) child.producingElement).genericReturnType)
                child.annotate(Primary)
            }
            builder.typed(module)
        }
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                if (element.name == "app.ProducerApplication") {
                    application = element
                    importModule(element, context.getClassElement("app.ProducerModule").get())
                }
            }, finish: { VisitorContext context ->
                importModule(application, context.getClassElement("app.LateModule").get())
            })]
        ApplicationContext beans = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { ProducesChild } from "java:producers";

@Singleton
export class Prefix {
    value(): string {
        return "prefixed";
    }
}

@Singleton
export class Suffix {
    value(): string {
        return "checkout";
    }
}

export class CheckoutProcessor {
    constructor(private readonly name: string) {
    }

    describe(): string {
        return this.name;
    }
}

export class LateProduct {
    describe(): string {
        return "late";
    }
}

export class ProducerModule {
    constructor(private readonly prefix: Prefix) {
    }

    @ProducesChild
    processor(suffix: Suffix): CheckoutProcessor {
        return new CheckoutProcessor(`${this.prefix.value()}-${suffix.value()}`);
    }

    helper(): string {
        return "not a producer";
    }
}

export class LateModule {
    @ProducesChild
    product(): LateProduct {
        return new LateProduct();
    }
}

@Singleton
export class ProducerApplication {
}
''')

        expect:
        ["ProducerModule", "CheckoutProcessor", "LateModule", "LateProduct"].every { beans.getBeanDefinitions(beans.classLoader.loadClass("app." + it)).size() == 1 }
        getBean(beans, "app.CheckoutProcessor").describe() == "prefixed-checkout"
        getBean(beans, "app.LateProduct").describe() == "late"

        cleanup:
        beans.close()
    }

    void "a method that returns a number produces a bean, and one that returns nothing produces none"() {
        given:
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext visitorContext ->
            if (element.name == "app.AccessProducers") {
                element.addAssociatedBean(element).produceBeans(ElementQuery.ALL_METHODS.onlyDeclared().named { it.startsWith("produce") }) { BeanElementBuilder child ->
                    child.annotate(AnnotationUtil.NAMED) { it.value(child.producingElement.name) }
                }
            }
        })]
        ApplicationContext context = buildContext('''
import type { int } from "micronaut";

export class Product {
    describe(): string {
        return "product";
    }
}

export class AccessProducers {
    produceProduct(): Product {
        return new Product();
    }

    produceNumber(): int {
        return 42;
    }

    produceNothing(): void {
    }
}
''')
        def number = context.allBeanDefinitions.find { it.stringValue(AnnotationUtil.NAMED).orElse(null) == "produceNumber" }

        expect:
        getBean(context, "app.Product", Qualifiers.byName("produceProduct")).describe() == "product"
        number.beanType.isPrimitive()
        context.getBean(number.beanType, Qualifiers.byName("produceNumber")) == 42
        !context.allBeanDefinitions.any { it.stringValue(AnnotationUtil.NAMED).orElse(null) == "produceNothing" }

        cleanup:
        context.close()
    }

    void "a visitor writes a file of the META-INF directory"() {
        given:
        visitors = [visitor(visitClass: { ClassElement element, VisitorContext context ->
                if (element.name == "app.Test") {
                    context.visitMetaInfFile("foo/bar.txt", element).get().openWriter().withCloseable { it.write("All good") }
                }
            })]
        def output = buildOutput("app", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
}
''')

        expect:
        new String(output["META-INF/foo/bar.txt"]) == "All good"
    }

    void "a mapper looks a class of TypeScript up that an annotation names"() {
        given:
        java('''
package converted;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface ConvertedProperty {
    Class<?> converter();
}
''', '''
package converted;

public interface AttributeConverter<X, Y> {
    Y toPersisted(X value);
}
''')
        mapper = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "converted.ConvertedProperty"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                String converter = annotation.stringValue("converter").get()
                ClassElement type = visitorContext.getClassElement(converter).get()
                String persisted = type.getTypeArguments("converted.AttributeConverter")["Y"].name
                return [AnnotationValue.builder("test.PersistedAs").member("converter", converter).member("value", persisted).build()]
            }
        }
        def introspection = buildBeanIntrospection("app", "Sale", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { ConvertedProperty } from "java:converted";
import type { AttributeConverter } from "java:converted";
import type { int } from "micronaut";

@Introspected
export class Quantity {
    constructor(readonly amount: int) {
    }
}

@Singleton
export class QuantityConverter implements AttributeConverter<Quantity, int> {
    toPersisted(value: Quantity): int {
        return value.amount;
    }
}

@Introspected
export class Sale {
    @ConvertedProperty({ converter: QuantityConverter })
    quantity: Quantity | null = null;
}
''')
        def quantity = introspection.getRequiredProperty("quantity", Object)

        expect:
        quantity.getAnnotation("converted.ConvertedProperty").annotationClassValue("converter").get().name == "app.QuantityConverter"
        quantity.stringValue("test.PersistedAs", "converter").get() == "app.QuantityConverter"
        quantity.stringValue("test.PersistedAs", "value").get() == "java.lang.Integer"
    }
}
