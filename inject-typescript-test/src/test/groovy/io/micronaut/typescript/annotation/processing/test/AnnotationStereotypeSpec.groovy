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
import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.PropertySource
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Type
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.AdvisedBeanType
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.runtime.context.scope.Refreshable
import io.micronaut.runtime.context.scope.ScopedProxy
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Circular
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.ReaderStereotype
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.RecoverableLike
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.ScopeOne
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.ScopeTwo
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.SomeOther
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Topic
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Topics
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Trace
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Traced
import jakarta.inject.Qualifier
import jakarta.inject.Scope
import spock.lang.PendingFeature

import java.lang.annotation.Documented
import java.lang.annotation.Retention

/**
 * The annotations that the annotations written as decorators carry, and visitors that add to them and take them away.
 */
class AnnotationStereotypeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = 'java:io.micronaut.typescript.annotation.processing.test.fixture.annotations'

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    void "the stereotypes of an annotation are found with it"() {
        given:
        AnnotationMetadata primary = buildBeanDefinition("app", "Test", '''
import { Primary } from "java:io.micronaut.context.annotation";

@Primary
export class Test {
}
''').annotationMetadata

        expect:
        primary.synthesize(Primary) instanceof Primary
        primary.synthesizeDeclared().size() == 1
        primary.hasDeclaredAnnotation(Primary)
        primary.hasAnnotation(Primary)
        primary.hasStereotype(AnnotationUtil.QUALIFIER)
        !primary.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        !primary.hasStereotype(AnnotationUtil.SINGLETON)
        // those of Java itself are left out
        !primary.hasStereotype(Documented)
        !primary.hasStereotype(Retention)

        when:
        AnnotationMetadata singleton = buildBeanDefinition("app", "Test", '''
import { Singleton } from "java:jakarta.inject";

export interface A {
    name(): string;
}

@Singleton
export class Test implements A {
    name(): string {
        return "a";
    }
}
''').annotationMetadata

        then:
        !singleton.hasDeclaredAnnotation(AnnotationUtil.SCOPE)
        singleton.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        singleton.hasSimpleDeclaredAnnotation("Singleton")
        singleton.hasSimpleAnnotation("Singleton")
        singleton.hasStereotype(AnnotationUtil.SINGLETON)
        singleton.hasStereotype(AnnotationUtil.SCOPE)
        singleton.getAnnotationNameByStereotype(AnnotationUtil.SINGLETON).get() == AnnotationUtil.SINGLETON
    }

    void "the closest annotation with a stereotype, and the names of those that have it"() {
        given:
        AnnotationMetadata scoped = typeMetadata("@ScopeTwo")
        AnnotationMetadata refreshable = typeMetadata("@Refreshable")

        expect:
        scoped.getAnnotationNameByStereotype(AnnotationUtil.SCOPE).get() == ScopeTwo.name

        and:
        !refreshable.getAnnotationNamesByStereotype(Around).contains(Refreshable.name)
        refreshable.getAnnotationNamesByStereotype(Around).contains(ScopedProxy.name)
    }

    void "a member that is another name for a member of a stereotype, which both have a default for"() {
        given:
        AnnotationMetadata metadata = typeMetadata(decorator)

        expect:
        metadata.hasAnnotation(ReaderStereotype)
        metadata.hasDeclaredStereotype(ConfigurationReader)
        metadata.stringValue(ConfigurationReader, "prefix").get() == value

        and: "what the annotation says itself is not what another stereotype of it says"
        metadata.getValue(Type, String).get() == "java.lang.Integer"
        metadata.stringValue(Type).get() == "java.lang.Integer"
        metadata.getAnnotationNamesByStereotype(Around).contains(RecoverableLike.name)

        where:
        decorator                   | value
        '@ReaderStereotype("test")' | "test"
        '@ReaderStereotype'         | "default"
    }

    void "an annotation that is put on itself"() {
        expect:
        buildClassElement("app", """
import { Circular } from "$FIXTURES";

export class Test {
    @Circular
    testMethod(): void {
    }
}
""", "Test") { it.findMethod("testMethod").get().hasAnnotation(Circular) }
    }

    void "what advice says of the advice it carries: #kind"() {
        given:
        AnnotationMetadata metadata = buildClassElement("app", """
import { Trace, Traced } from "$FIXTURES";

$source
""", "Test") { MutableAnnotationMetadata.of(it.targetAnnotationMetadata) }
        metadata = writeAndLoadMetadata("app.Test", metadata)

        expect:
        metadata.hasAnnotation(Trace)
        metadata.getValue(Trace, "type").get() == new AnnotationClassValue(type)
        metadata.getValue(Trace, "types").get() == [new AnnotationClassValue(type)] as AnnotationClassValue[]
        metadata.hasStereotype(Trace)
        metadata.hasDeclaredAnnotation(Trace) == declared
        metadata.hasStereotype(Around)
        metadata.hasStereotype(SomeOther)
        metadata.hasStereotype(AnnotationUtil.SCOPE)
        !metadata.hasDeclaredAnnotation(AnnotationUtil.SCOPE)
        !metadata.hasDeclaredAnnotation(Around)
        metadata.isPresent(Around, "hotswap") == hotswap
        metadata.isTrue(Around, "hotswap") == hotswap
        metadata.isTrue(Around, "proxyTarget")
        metadata.isFalse(Around, "lazy")
        metadata.getValue(Around, "lazy").isPresent()
        metadata.getAnnotationNamesByStereotype(Around.name) == [Trace.name, SomeOther.name]

        and: "a default is not a value"
        metadata.getValue(SomeOther, "testDefault", String).get() == "foo"
        !metadata.isPresent(SomeOther, "testDefault")
        !hotswap || metadata.isTrue(Trace, "something")

        where:
        kind                                           | type            | declared | hotswap
        "on the class"                                 | "app.Test"      | true     | true
        "on the class, with the default"               | "app.Test"      | true     | false
        "on a Java interface"                          | Traced.name     | false    | true
        "on the superclass"                            | "app.SuperTest" | false    | true
        "on a Java interface of the superclass"        | Traced.name     | false    | true
        source << ['@Trace({ type: Test, types: [Test], something: true })\nexport class Test {\n}',
                   '@Trace({ type: Test, types: [Test] })\nexport class Test {\n}',
                   'export class Test implements Traced {\n}',
                   '@Trace({ type: SuperTest, types: [SuperTest], something: true })\nexport class SuperTest {\n}\nexport class Test extends SuperTest {\n}',
                   'export class SuperTest implements Traced {\n}\nexport class Test extends SuperTest {\n}']
    }

    void "what the class says overrides what the superclass says of the same annotation"() {
        given:
        AnnotationMetadata metadata = buildClassElement("app", """
import { Trace } from "$FIXTURES";

@Trace({ type: SuperTest, types: [SuperTest], something: true })
export class SuperTest {
}

@Trace({ type: Test, types: [Test], something: false })
export class Test extends SuperTest {
}
""", "Test") { it.annotationMetadata }

        expect:
        metadata.hasDeclaredAnnotation(Trace)
        metadata.getValue(Trace, "type").get() == new AnnotationClassValue("app.Test")
        metadata.getValue(Trace, "types").get() == [new AnnotationClassValue("app.Test")] as AnnotationClassValue[]
        metadata.hasStereotype(Around)
        metadata.hasStereotype(SomeOther)
        metadata.hasStereotype(AnnotationUtil.SCOPE)
        !metadata.hasDeclaredAnnotation(AnnotationUtil.SCOPE)
        !metadata.hasDeclaredAnnotation(Around)
        metadata.getValue(Around, "hotswap").isPresent()
        metadata.isFalse(Around, "hotswap")
        metadata.isTrue(Around, "proxyTarget")
        metadata.isFalse(Around, "lazy")
    }

    void "the stereotypes of the annotation of a method, of its class and of the method it implements"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@io.micronaut.context.annotation.Primary
@Retention(RetentionPolicy.RUNTIME)
@Inherited
public @interface MyAnn {
}
''', '''
package beside;

public interface Api {
    @MyAnn
    void testMethod();
}
''')
        String source = '''
import { Api } from "java:beside";
import { Executable, Primary } from "java:io.micronaut.context.annotation";

export class Declared {
    @Primary
    testMethod(): void {
    }
}

export class Implemented implements Api {
    testMethod(): void {
    }
}

@Primary
export class OfClass {
    @Executable
    testMethod(): void {
    }
}
'''
        def method = { String type, Closure<Boolean> check -> buildClassElement("app", source, type) { check(it.findMethod("testMethod").get().methodAnnotationMetadata) } }

        expect:
        method("Declared") { AnnotationMetadata of ->
            of.hasDeclaredAnnotation(Primary) && of.hasAnnotation(Primary) && of.hasStereotype(AnnotationUtil.QUALIFIER) &&
                !of.hasDeclaredAnnotation(AnnotationUtil.SINGLETON) && !of.hasStereotype(AnnotationUtil.SINGLETON)
        }
        method("Implemented") { AnnotationMetadata of ->
            !of.hasDeclaredAnnotation(Primary) && !of.hasAnnotation(Primary) && of.hasStereotype(Primary) && of.hasStereotype(AnnotationUtil.QUALIFIER) &&
                !of.hasDeclaredAnnotation(AnnotationUtil.SINGLETON) && !of.hasStereotype(AnnotationUtil.SINGLETON)
        }
        buildBeanDefinition("app", "OfClass", source).getRequiredMethod("testMethod").annotationMetadata.with {
            !it.hasDeclaredAnnotation(Primary) && it.hasAnnotation(Primary) && it.hasStereotype(AnnotationUtil.QUALIFIER) &&
                !it.hasDeclaredAnnotation(AnnotationUtil.SINGLETON) && !it.hasStereotype(AnnotationUtil.SINGLETON)
        }
    }

    void "a decorator has a placeholder of the configuration in it, or not: #decorator"() {
        given:
        AnnotationMetadata metadata = buildBeanDefinition("app", "Test", """
import { Executable, Property, PropertySource, Prototype, Value } from "java:io.micronaut.context.annotation";

@Prototype
export class Test {
    $decorator
    @Executable
    test(): void {
    }
}
""").getRequiredMethod("test").annotationMetadata

        expect:
        metadata.hasPropertyExpressions() == expressions

        where:
        decorator                                                                     | expressions
        '@Value("foo.bar")'                                                           | false
        '@Value("${foo.bar}")'                                                        | true
        '@Property({ name: "${foo.bar}" })'                                           | true
        '@Property({ name: "foo.bar" })'                                              | false
        '@Property({ name: "${foo.bar}" }) @Property({ name: "foo.bar" })'            | true
        '@Property({ name: "foo.bar" }) @Property({ name: "foo.another" })'           | false
        '@PropertySource([Property({ name: "${foo.bar}" }), Property({ name: "b" })])' | true
        '@PropertySource([Property({ name: "foo.bar" }), Property({ name: "b" })])'   | false
    }

    void "what a visitor adds to an annotation is a stereotype of it: #declared"() {
        given:
        if (inPackage == "beside") {
            java(*["MyQualifier", "MyScope", "MyAdvice", "MyAnnotation"].collect {
                "package beside;\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.RUNTIME)\npublic @interface $it {\n}\n".toString()
            })
        }
        start { VisitorContext visitorContext ->
            visitorContext.getClassElement(inPackage + ".MyQualifier").get().annotate(Qualifier)
            visitorContext.getClassElement(inPackage + ".MyScope").get().annotate(Scope)
            visitorContext.getClassElement(inPackage + ".MyAnnotation").get().annotate(inPackage + ".MyScope")
            visitorContext.getClassElement(inPackage + ".MyAdvice").get().annotate(InterceptorBinding) { it.member("value", new AnnotationClassValue(inPackage + ".MyAdvice")) }
        }
        ApplicationContext context = buildContext(imports + '''
import { InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Inject } from "java:jakarta.inject";

@MyQualifier
export class Other {
}

@MyScope
export class TestBean {
    @Inject @MyQualifier other!: Other;

    hasOther(): boolean {
        return this.other instanceof Other;
    }
}

@MyAnnotation
export class StereotypeTest {
}

@MyScope
export class AdvisedBean {
    @MyAdvice
    test(name: string): string {
        return name;
    }
}

@InterceptorBean(MyAdvice)
export class MyInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return String(context.proceed()).toUpperCase();
    }
}
''')

        expect:
        getBean(context, "app.StereotypeTest") != null
        getBean(context, "app.TestBean").hasOther()
        getBeanDefinition(context, "app.StereotypeTest").getAnnotationNameByStereotype(AnnotationUtil.SCOPE).get() == inPackage + ".MyScope"
        getBeanDefinition(context, "app.TestBean").injectedFields.first().annotationMetadata.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)
        getBean(context, "app.AdvisedBean") instanceof Intercepted
        getBean(context, "app.AdvisedBean").test("foo") == "FOO"

        cleanup:
        context.close()

        where:
        declared << ["in Java", "in TypeScript"]
        inPackage << ["beside", "app"]
        imports << ['import { MyAdvice, MyAnnotation, MyQualifier, MyScope } from "java:beside";', '''
import { annotation } from "micronaut";

export const MyAdvice = annotation();
export const MyAnnotation = annotation();
export const MyQualifier = annotation();
export const MyScope = annotation();
''']
    }

    @PendingFeature(reason = "Which fields are injected is decided before the visitors run, when the Java types are written. It fails with no field of that name in the Java type where the annotation is of Java, and the field stays undefined where it is of TypeScript")
    void "an annotation that a visitor makes a qualifier injects a field: #declared"() {
        given:
        if (inPackage == "beside") {
            java("package beside;\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.RUNTIME)\npublic @interface MyQualifier {\n}\n")
        }
        start { VisitorContext visitorContext -> visitorContext.getClassElement(inPackage + ".MyQualifier").get().annotate(Qualifier) }
        ApplicationContext context = buildContext(imports + '''
import { Singleton } from "java:jakarta.inject";

@Singleton
@MyQualifier
export class Other {
}

@Singleton
export class TestBean {
    @MyQualifier other!: Other;

    hasOther(): boolean {
        return this.other instanceof Other;
    }
}
''')

        expect:
        getBean(context, "app.TestBean").hasOther()

        cleanup:
        context?.close()

        where:
        declared        | inPackage | imports
        "in Java"       | "beside"  | 'import { MyQualifier } from "java:beside";'
        "in TypeScript" | "app"     | 'import { annotation } from "micronaut";\nexport const MyQualifier = annotation();\n'
    }

    void "an annotation added to an annotation keeps its own stereotypes in the index"() {
        given:
        start { VisitorContext visitorContext ->
            visitorContext.getClassElement("app.MyDeclaredStereotype").get().annotate("app.MyAddedScope")
        }
        def definition = buildBeanDefinition("app", "Test", '''
import { InterceptorBinding } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

// The one core annotation carrying the marker, which makes everything composing it retainable
export const MyScopeMarker = annotation(InterceptorBinding);
export const MyOtherMarker = annotation();
export const MyAddedScope = annotation(MyScopeMarker, MyOtherMarker);
export const MyDeclaredStereotype = annotation();

@Singleton
@MyDeclaredStereotype
export class Test {
}
''')

        expect:
        definition.hasStereotype("app.MyAddedScope")
        definition.getAnnotationNamesByStereotype("app.MyScopeMarker") == ["app.MyAddedScope"]
        definition.getAnnotationNamesByStereotype("app.MyOtherMarker") == ["app.MyAddedScope"]

        and: "the retainable occurrence is still retained by the annotation composing it"
        definition.getAnnotation("app.MyAddedScope").stereotypes*.annotationName == ["app.MyScopeMarker"]
    }

    void "a visitor takes an annotation away: #kind"() {
        given:
        visit { it.removeAnnotation(ScopeOne.name) }
        if (kind == "replaced") {
            visit { it.annotate(Prototype) }
        }
        if (kind == "by a predicate") {
            visitors.clear()
            visit { it.removeAnnotationIf { it.annotationName == ScopeOne.name } }
        }
        def definition = buildBeanDefinition("app", "Test", source("@ScopeOne"))

        expect:
        definition.getAnnotationNamesByStereotype(AnnotationUtil.SCOPE) == (kind == "replaced" ? [Prototype.name] : [])
        definition.hasStereotype(AnnotationUtil.SCOPE) == (kind == "replaced")
        definition.hasDeclaredAnnotation(Prototype) == (kind == "replaced")
        !definition.hasDeclaredAnnotation(ScopeOne)

        where:
        kind << ["removed", "replaced", "by a predicate"]
    }

    void "a visitor takes a stereotype away, and not what it carries"() {
        given:
        visit { it.removeStereotype(ScopeOne.name) }
        def definition = buildBeanDefinition("app", "Test", source("@ScopeTwo"))

        expect:
        !definition.hasStereotype(ScopeOne)
        !definition.hasDeclaredStereotype(ScopeOne)
        definition.getAnnotationNamesByStereotype(AnnotationUtil.SCOPE) == [ScopeTwo.name]
    }

    void "a visitor takes advice away, and the class is not advised"() {
        given:
        visit { it.removeAnnotation(Trace.name) }
        def definition = buildBeanDefinition("app", "Test", source('@Trace({ type: Test, types: Test })'))

        expect:
        !(definition instanceof AdvisedBeanType)
        !definition.hasStereotype(AnnotationUtil.ANN_AROUND)
        !definition.hasAnnotation(AnnotationUtil.ANN_AROUND)
        !definition.hasAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDINGS)
    }

    void "a class whose only bean annotation a visitor takes away is no bean: #decorator"() {
        given:
        visit {
            it.removeAnnotation(Trace.name)
            it.removeAnnotation(AnnotationUtil.SINGLETON)
        }

        expect:
        buildBeanDefinition("app", "Test", source(decorator).replace("@Bean\n", "")) == null

        where:
        decorator << ['@Trace({ type: Test, types: Test })', "@Singleton"]
    }

    void "a visitor takes every occurrence of a repeatable annotation away"() {
        given:
        visit {
            it.removeAnnotation(Topic.name)
            it.removeAnnotation(Property.name)
        }
        def definition = buildBeanDefinition("app", "Test", source('''
@Topic("one")
@Topic("two")
@Property({ name: "one", value: "1" })
@Property({ name: "two", value: "2" })
'''))

        expect:
        !definition.hasDeclaredAnnotation(Topics)
        !definition.hasDeclaredAnnotation(Topic)
        !definition.hasDeclaredAnnotation(PropertySource)
        !definition.hasDeclaredAnnotation(Property)
        definition.getAnnotationValuesByType(Property).empty
    }

    void "annotations that Java does not keep for the run time are left out"() {
        given:
        List<String> annotations = [
            "Missing4"   : "@Retention(RetentionPolicy.SOURCE)",
            "NotMissing2": "@Retention(RetentionPolicy.RUNTIME)",
            "NotMissing3": "@Retention(RetentionPolicy.RUNTIME)",
            "NotMissing4": "@Retention(RetentionPolicy.RUNTIME)",
            "NotMissing5": "@Retention(RetentionPolicy.RUNTIME)",
            "NotMissing6": "@Retention(RetentionPolicy.RUNTIME)",
            "NoRetention": "",
            "Missing1"   : "@Missing4 @NotMissing2 @Retention(RetentionPolicy.SOURCE)",
            "Missing2"   : "@NotMissing3 @Retention(RetentionPolicy.CLASS)",
            "Missing3"   : "@NotMissing4 @Retention(RetentionPolicy.SOURCE)",
            "NotMissing1": "@Missing1 @Missing2 @Missing3 @NotMissing6 @Retention(RetentionPolicy.RUNTIME)"
        ].collect { name, on ->
            "package beside;\nimport java.lang.annotation.*;\n@Inherited\n@Documented\n$on\n@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE, ElementType.TYPE, ElementType.FIELD})\npublic @interface $name {\n}\n".toString()
        }
        java(*annotations)
        def definition = buildBeanDefinition("app", "Test", '''
import { Missing1, Missing2, Missing3, NoRetention, NotMissing1, NotMissing5 } from "java:beside";
import { Inject, Singleton } from "java:jakarta.inject";

export class Part {
}

@Missing1
@Missing2
@Missing3
@NoRetention
@NotMissing1
@NotMissing5
@Singleton
export class Test {
    @Inject
    @Missing1
    @NotMissing1
    part!: Part;
}
''')

        expect:
        // an annotation without a retention is kept, as in Java: Micronaut reads it as one of the run time
        definition.annotationNames + definition.stereotypeAnnotationNames ==
            ["jakarta.inject.Singleton", "jakarta.inject.Scope", "beside.NoRetention", "beside.NotMissing1", "beside.NotMissing2", "beside.NotMissing3",
             "beside.NotMissing4", "beside.NotMissing5", "beside.NotMissing6"] as Set
        !definition.injectedFields.first().annotationMetadata.hasAnnotation("beside.Missing1")
        definition.injectedFields.first().annotationMetadata.hasAnnotation("beside.NotMissing1")
    }

    private static String source(String decorators) {
        return """
import { ReaderStereotype, ScopeOne, ScopeTwo, Topic, Trace } from "$FIXTURES";
import { Bean, Property } from "java:io.micronaut.context.annotation";
import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { Singleton } from "java:jakarta.inject";

$decorators
@Bean
export class Test {
}
"""
    }

    // as the element of the class has it: @Bean, and what the visitors of Micronaut add, are not part of the test
    private AnnotationMetadata typeMetadata(String decorator) {
        return buildClassElement("app", source(decorator).replace("@Bean\n", ""), "Test") { it.annotationMetadata }
    }

    private void start(Closure<?> starting) {
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                starting.call(visitorContext)
            }
        }
    }

    private void visit(Closure<?> visiting) {
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                visiting.call(element)
            }
        }
    }
}
