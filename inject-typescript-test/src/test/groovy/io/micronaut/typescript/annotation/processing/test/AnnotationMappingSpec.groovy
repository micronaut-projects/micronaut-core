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

import io.micronaut.context.annotation.ConfigurationInject
import io.micronaut.core.annotation.Creator
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.NonNull
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.HttpMethodMapping
import io.micronaut.http.annotation.QueryValue
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.MyRequirements
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.MyRequires
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.SourceDefaults

import java.lang.annotation.Inherited
import java.lang.annotation.RetentionPolicy

/**
 * Mappers, transformers and remappers of annotations written as decorators, and visitors that replace decorators.
 */
class AnnotationMappingSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = 'java:io.micronaut.typescript.annotation.processing.test.fixture.annotations'

    private Collection<TypeElementVisitor> visitors = []
    private Map<String, AnnotationMapper> mappers = [:]
    private Map<String, AnnotationTransformer> transformers = [:]
    private Map<String, AnnotationRemapper> remappers = [:]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        return transformers[annotationName] == null ? [] : [transformers[annotationName]]
    }

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return remappers[packageName] == null ? [] : [remappers[packageName]]
    }

    void "a transformer replaces an annotation"() {
        given:
        transform("app.ToTransform") { [AnnotationValue.builder("test.ToTransformOther").build()] }
        def definition = buildBeanDefinition("app", "Test", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

const ToTransform = annotation();

@ToTransform
@Singleton
export class Test {
}
''')

        expect:
        !definition.hasAnnotation("app.ToTransform")
        definition.hasAnnotation("test.ToTransformOther")
    }

    void "a transformer keeps an annotation for the run time that Java keeps for the source only"() {
        given:
        String source = """
import { SourceDefaults } from "$FIXTURES";
import { Singleton } from "java:jakarta.inject";

@SourceDefaults
@Singleton
export class Test {
}
"""

        expect:
        !buildBeanDefinition("app", "Test", source).hasAnnotation(SourceDefaults)

        when:
        transform(SourceDefaults.name) { [AnnotationValue.builder(it, RetentionPolicy.RUNTIME).build()] }

        then:
        buildBeanDefinition("app", "Test", source).hasAnnotation(SourceDefaults)
    }

    void "a mapper adds an annotation to a property"() {
        given:
        map("app.CustomEmbeddedId") { [AnnotationValue.builder("app.EmbeddedId").build()] }
        def names = { String decorator ->
            buildClassElement("app", """
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

const Id = annotation();
const EmbeddedId = annotation(Id);
const CustomEmbeddedId = annotation();

export interface Key {
    part: string;
}

@Introspected
export class MyEntity {
    constructor(@$decorator public id: Key) {
    }
}
""", "MyEntity") { ClassElement element ->
                def id = element.beanProperties[0]
                assert id.hasStereotype("app.Id")
                assert id.hasStereotype("app.EmbeddedId")
                [id.annotationNames, id.declaredAnnotationNames]
            }
        }
        def mapped = names("CustomEmbeddedId")
        def notMapped = names("EmbeddedId")

        expect:
        mapped[0] == notMapped[0] + ["app.CustomEmbeddedId"]
        mapped[1] == notMapped[1] + ["app.CustomEmbeddedId"]
    }

    void "a mapper that makes a property nullable leaves it not non-null"() {
        given:
        map("app.MaybeMissing") { [AnnotationValue.builder("jakarta.annotation.Nullable").build()] }
        def introspection = buildBeanIntrospection("app", "Pojo", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

const MaybeMissing = annotation();

@Introspected
export class Pojo {
    constructor(@MaybeMissing readonly surname: string) {
    }
}
''')

        expect:
        !introspection.getProperty("surname").get().isNonNull()
        introspection.getProperty("surname").get().isNullable()
    }

    void "#kind makes one annotation two values of a repeatable one"() {
        given:
        def values = { ["a", "b"].collect { AnnotationValue.builder(MyRequires).member("property", it).build() } }
        switch (kind) {
            case "a mapper": map("app.MakeMeRepeatable", values); break
            case "a transformer": transform("app.MakeMeRepeatable", values); break
            case "a remapper": remap("app") { it.annotationName == "app.MakeMeRepeatable" ? values() : [it] }
        }
        def definition = buildBeanDefinition("app", "Test", '''
import { Bean } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";

const MakeMeRepeatable = annotation();

@Bean
@MakeMeRepeatable
export class Test {
}
''')

        expect:
        // what is mapped stays, and what is transformed or remapped is gone
        definition.hasAnnotation("app.MakeMeRepeatable") == (kind == "a mapper")
        definition.getAnnotationValuesByType(MyRequires)*.stringValue("property")*.get() == ["a", "b"]

        where:
        kind << ["a mapper", "a transformer", "a remapper"]
    }

    void "#kind makes one annotation one value of a repeatable one, in its container"() {
        given:
        def value = { [AnnotationValue.builder(Requires).member("property", "foo.bar").build()] }
        kind == "a mapper" ? map("app.Single", value) : transform("app.Single", value)
        def definition = buildBeanDefinition("app", "Test", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

const Single = annotation();

@Single
@Singleton
export class Test {
}
''')

        expect:
        definition.hasAnnotation(Requirements)
        definition.getAnnotationValuesByType(Requires)*.stringValue("property")*.get() == ["foo.bar"]

        where:
        kind << ["a mapper", "a transformer"]
    }

    void "a mapper is given an annotation with the defaults of its members: #declared"() {
        given:
        map(name) {
            assert it.getRequiredValue("property", String) == "foo"
            assert it.getRequiredValue("count", Integer) == 123
            ["fooX", "barX"].collect { AnnotationValue.builder(MyRequires).member("property", it).build() }
        }
        def definition = buildBeanDefinition("app", "Test", """
import { Bean } from "java:io.micronaut.context.annotation";
import { SourceDefaults } from "$FIXTURES";
import { annotation } from "micronaut";
import type { int } from "micronaut";

class OwnDefaultsMembers {
    property?: string = "foo";
    count?: int = 123;
}
const OwnDefaults = annotation(OwnDefaultsMembers);

@Bean
@$decorator
export class Test {
}
""")

        expect:
        definition.hasAnnotation(name) == kept
        definition.getAnnotationValuesByType(MyRequires)*.stringValue("property")*.get() == ["fooX", "barX"]

        where:
        declared        | decorator        | name                | kept
        "in Java"       | "SourceDefaults" | SourceDefaults.name | false
        "in TypeScript" | "OwnDefaults"    | "app.OwnDefaults"   | true
    }

    void "a visitor reads the defaults of the members of a decorator"() {
        given:
        boolean seen = false
        visit { ClassElement element, VisitorContext context ->
            if (element.name == "app.Test") {
                def annotation = element.getAnnotation(SourceDefaults)
                assert annotation.getRequiredValue("property", String) == "foo"
                assert annotation.getRequiredValue("count", Integer) == 123
                seen = true
            }
        }
        buildBeanDefinition("app", "Test", """
import { Bean } from "java:io.micronaut.context.annotation";
import { SourceDefaults } from "$FIXTURES";

@SourceDefaults
@Bean
export class Test {
}
""")

        expect:
        seen
    }

    void "a transformed annotation of a method is inherited as what it is transformed to is: #declared"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface MyGet {
}
''', '''
package beside;

public interface HelloApi {
    @MyGet
    @io.micronaut.context.annotation.Executable
    String getHelloWorld();
}
''')
        // @Get is @Inherited and @MyGet is not
        transform("beside.MyGet") { [AnnotationValue.builder(Get).build()] }
        def method = buildBeanDefinition("app", "Test", source).getRequiredMethod("getHelloWorld")

        expect:
        method.hasAnnotation(Get)
        method.hasStereotype(HttpMethodMapping)

        when:
        transform("beside.MyGet") { [it.mutate().stereotype(AnnotationValue.builder(Inherited).build()).build()] }
        method = buildBeanDefinition("app", "Test", source).getRequiredMethod("getHelloWorld")

        then: "also where the transformer says that the annotation is"
        method.hasAnnotation("beside.MyGet")

        where:
        declared << ["by an interface of Java", "by a class of TypeScript"]
        source << ['''
import { Bean } from "java:io.micronaut.context.annotation";
import { HelloApi } from "java:beside";

@Bean
export class Test implements HelloApi {
    getHelloWorld(): string {
        return "Hello world";
    }
}
''', '''
import { Bean, Executable } from "java:io.micronaut.context.annotation";
import { MyGet } from "java:beside";

export class Base {
    @MyGet
    @Executable
    getHelloWorld(): string {
        return "";
    }
}

@Bean
export class Test extends Base {
    override getHelloWorld(): string {
        return "Hello world";
    }
}
''']
    }

    void "an annotation that is not inherited, and not transformed, is not inherited"() {
        when:
        def method = buildBeanDefinition("app", "Test", '''
import { Bean, Executable } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";

const MyGet = annotation();

export class Base {
    @MyGet
    getHelloWorld(): string {
        return "";
    }
}

@Bean
export class Test extends Base {
    @Executable
    override getHelloWorld(): string {
        return "Hello world";
    }
}
''').getRequiredMethod("getHelloWorld")

        then:
        !method.hasAnnotation("app.MyGet")
    }

    void "what an annotation is mapped to brings its stereotypes"() {
        given:
        map("app.CustomCreator") { [AnnotationValue.builder(ConfigurationInject).build()] }
        map("app.CustomQuery") { [AnnotationValue.builder(QueryValue).value("test").build()] }
        map("app.CustomGet") { [AnnotationValue.builder(Get).value("/test").build()] }
        map("app.CustomHeader") { [AnnotationValue.builder(Header).member("name", "test").value("test").build()] }
        String source = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

const CustomCreator = annotation();
const CustomQuery = annotation();
const CustomGet = annotation();
const CustomHeader = annotation();

@Singleton
export class Test {
    @CustomCreator
    @CustomQuery
    create(): string {
        return "";
    }

    @CustomGet
    test(): void {
    }

    @Executable
    header(@CustomHeader query: string): string {
        return query;
    }
}
'''

        expect:
        buildClassElement("app", source, "Test") { ClassElement element ->
            element.findMethod("create").get().with {
                assert it.hasAnnotation(ConfigurationInject)
                assert it.hasDeclaredAnnotation(ConfigurationInject)
                assert it.hasStereotype(Creator)
                assert !it.hasDeclaredAnnotation(Creator)
                assert it.hasAnnotation(QueryValue)
                assert it.stringValue(QueryValue).get() == "test"
                assert it.hasStereotype(Bindable)
                assert it.stringValue(Bindable).get() == "test"
            }
            // and the annotation that is mapped does not have them
            assert element.findMethod("test").get().methodAnnotationMetadata.getAnnotationNamesByStereotype(HttpMethodMapping.name) == [Get.name]
            true
        }

        when: "a repeatable annotation, read back"
        Header header = buildBeanDefinition("app", "Test", source).getRequiredMethod("header", String).arguments[0].synthesize(Header)

        then:
        header.name() == "test"
        header.value() == "test"
    }

    void "a remapper sees the stereotypes of an annotation, also the one a visitor added"() {
        given:
        List<List<String>> stereotypes = []
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                visitorContext.getClassElement("app.Ripe").ifPresent { it.annotate("app.Extra") }
            }
        }
        remap("app") {
            if (it.annotationName == "app.Ripe") {
                stereotypes.add(it.stereotypes*.annotationName)
            }
            [it]
        }
        def definition = buildBeanDefinition("app", "Fruit", '''
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

const Extra = annotation();
const Ripe = annotation(Qualifier);

export class Tree {
}

@Singleton
export class Fruit {
    @Inject
    setTree(@Ripe tree: Tree): void {
    }
}
''')

        expect: "every build of the annotation"
        !stereotypes.empty
        stereotypes.every { it.contains("jakarta.inject.Qualifier") }
        stereotypes.every { it.contains("app.Extra") }

        and:
        definition.injectedMethods[0].arguments[0].annotationMetadata.hasAnnotation("app.Ripe")
        definition.injectedMethods[0].arguments[0].annotationMetadata.hasStereotype("app.Extra")
    }

    void "@Nullable and @NonNull of Micronaut are read as those of Jakarta, and so is a type that includes null"() {
        given:
        def definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { NonNull, Nullable } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Executable
    test(@NonNull one: string, @Nullable two: string, three: string | null, four: string | undefined, five: string): void {
    }
}
''')
        def arguments = definition.executableMethods.first().arguments

        expect:
        arguments[0].annotationMetadata.hasAnnotation(AnnotationUtil.NON_NULL)
        !arguments[0].annotationMetadata.hasAnnotation(NonNull)
        arguments[0].isNonNull()
        arguments[0].isDeclaredNonNull()
        !arguments[0].isNullable()
        !arguments[0].isDeclaredNullable()

        and:
        arguments[1..3].every { it.annotationMetadata.hasAnnotation(AnnotationUtil.NULLABLE) }
        arguments[1..3].every { !it.annotationMetadata.hasAnnotation(Nullable) }
        arguments[1..3].every { it.isNullable() && it.isDeclaredNullable() && !it.isNonNull() && !it.isDeclaredNonNull() }

        and: "a type without null says nothing more than that it is not nullable"
        !arguments[4].isNullable()
        !arguments[4].isDeclaredNullable()
    }

    void "a visitor collects repeated decorators of the class and of a field: #kind"() {
        given:
        visit { ClassElement element, VisitorContext context ->
            if (element.name == "app.Test") {
                List<AnnotationValue<MyRequires>> values = ((kind == "replaced" ? [element] : []) + element.fields).collectMany {
                    assert !it.getAnnotation(MyRequirements).getAnnotations("value", MyRequires).empty
                    it.getAnnotationValuesByType(MyRequires)
                }
                element.annotate(MyRequirements) { it.values(values as AnnotationValue[]) }
            }
        }
        def definition = buildBeanDefinition("app", "Test", """
import { MyRequires } from "$FIXTURES";
import { Bean } from "java:io.micronaut.context.annotation";
import { Inject } from "java:jakarta.inject";

export class Part {
}

@MyRequires({ property: "foo" })
@MyRequires({ property: "bar" })
@Bean
export class Test {
    @Inject
    @MyRequires({ property: "xyz" })
    myField!: Part;
}
""")

        expect:
        definition.getAnnotationValuesByType(MyRequires)*.stringValue("property")*.get() as Set == ["foo", "bar", "xyz"] as Set
        definition.getAnnotationValuesByType(MyRequires).size() == 3

        where:
        kind << ["added", "replaced"]
    }

    void "a visitor adds a repeatable annotation the compilation has not seen: #type.simpleName"() {
        given:
        visit { ClassElement element, VisitorContext context ->
            if (element.name == "app.Test") {
                element.annotate(container) {
                    it.values(["foo", "bar"].collect { AnnotationValue.builder(type).member("property", it).build() } as AnnotationValue[])
                }
            }
        }
        def definition = buildBeanDefinition("app", "Test", '''
import { Bean } from "java:io.micronaut.context.annotation";

@Bean
export class Test {
}
''')

        expect:
        definition.getAnnotationValuesByType(type)*.stringValue("property")*.get() == ["foo", "bar"]

        where:
        type                 | container
        MyRequires           | MyRequirements
        MyRequirements.Inner | MyRequirements.Inners
    }

    private void visit(Closure<?> visiting) {
        visitors << new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                visiting.call(element, context)
            }
        }
    }

    private void map(String annotation, Closure<List<AnnotationValue<?>>> mapping) {
        mappers[annotation] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return annotation
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue value, VisitorContext visitorContext) {
                return mapping.call(value)
            }
        }
    }

    private void transform(String annotation, Closure<List<AnnotationValue<?>>> transformation) {
        transformers[annotation] = new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return annotation
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue value, VisitorContext visitorContext) {
                return transformation.call(value)
            }
        }
    }

    private void remap(String packageOfAnnotations, Closure<List<AnnotationValue<?>>> remapping) {
        remappers[packageOfAnnotations] = new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return packageOfAnnotations
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> value, VisitorContext visitorContext) {
                return remapping.call(value)
            }
        }
    }
}
