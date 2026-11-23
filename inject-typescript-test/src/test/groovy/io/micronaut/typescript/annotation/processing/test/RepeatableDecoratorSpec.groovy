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

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.http.annotation.Header
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.OneRequires
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Topic
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.Topics

/**
 * Decorators that are written more than once, of a repeatable annotation of Java or of TypeScript.
 */
class RepeatableDecoratorSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FIXTURES = 'java:io.micronaut.typescript.annotation.processing.test.fixture.annotations'

    private static final String Q = 'app.Q'
    private static final String QS = 'app.Qs'

    private static final String DECLARED = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Inherited, Repeatable } from "java:java.lang.annotation";
import type { Runnable } from "java:java.lang";
import { Inject, Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Foo = annotation<{ value: string }>();

class QsMembers {
    declare value: (typeof Q)[];
}
export const Qs = annotation(QsMembers);

@Qualifier
@Repeatable(Qs)
class QMembers {
    declare value: string;
}
export const Q = annotation(QMembers);
'''

    void "the requirements of a class and of its annotations are combined: #decorators"() {
        given:
        BeanDefinition definition = define(decorators.join("\n"))
        def metadata = definition.annotationMetadata
        int count = decorators.sum { it.startsWith("@Two") ? 2 : 1 }
        boolean declared = decorators.any { it.startsWith("@Requires") }

        expect:
        metadata.getAnnotationValuesByType(Requires).size() == count
        metadata.synthesizeAnnotationsByType(Requires).length == count
        metadata.hasStereotype(Requires)
        metadata.hasStereotype(Requirements)
        metadata.hasAnnotation(Requires) == declared
        metadata.hasAnnotation(Requirements) == declared

        where:
        decorators << [
            ["@OneRequires", '@Requires({ property: "bar" })'],
            ['@Requires({ property: "bar" })', "@OneRequires"],
            ["@OneRequires", "@TwoRequires"],
            ["@TwoRequires", "@OneRequires"],
            ["@OneRequires", '@Requires({ property: "bar" })', '@Requires({ property: "another" })'],
            ['@Requires({ property: "bar" })', '@Requires({ property: "another" })', "@OneRequires"],
            ["@TwoRequires", '@Requires({ property: "bar" })', '@Requires({ property: "another" })'],
            ["@TwoRequires", '@Requires({ property: "bar" })'],
            ['@Requires({ property: "bar" })', "@TwoRequires"]
        ]
    }

    void "a decorator that is written twice is in the container"() {
        given:
        BeanDefinition definition = define('@Requires({ property: "blah", value: "bar" })\n@Requires({ classes: Test })')
        def container = definition.getValue(Requirements).get()

        expect:
        definition.hasDeclaredAnnotation(Requirements)
        container.length == 2
        container.every { it instanceof AnnotationValue }
        container[0].values == [property: "blah", value: "bar"]
        container[1].values.keySet() as List == ["classes"]
        container[1].values.get("classes") == [new AnnotationClassValue<>("app.Test")] as AnnotationClassValue[]
        definition.synthesize(Requirements).value()*.property() == ["blah", ""]
        definition.synthesize(Requirements).value()*.value() == ["bar", ""]
        definition.synthesizeAnnotationsByType(Requires)*.property() == ["blah", ""]
    }

    void "the container is written by hand, with a member beside the values"() {
        given:
        BeanDefinition definition = define('@Topics({ connectionName: "test", value: [Topic("hello"), Topic("world")] })')

        expect:
        definition.getValue(Topics, "connectionName", String).get() == "test"
        definition.getAnnotationValuesByType(Topic)*.stringValue()*.get() == ["hello", "world"]
    }

    void "a repeatable annotation that is the value of a member stays there"() {
        given:
        BeanDefinition definition = define('''
@OneRequires({ properties: Property({ name: "prop1", value: "value1" }) })
@Other({ properties: [Property({ name: "prop2", value: "value2" })] })
''')
        def properties = definition.synthesize(OneRequires).properties()
        def other = definition.getAnnotation("app.Other").getAnnotations("properties")

        expect:
        properties*.name() == ["prop1"]
        properties*.value() == ["value1"]
        other*.values == [[name: "prop2", value: "value2"]]
    }

    void "those of a method are combined with those of its class"() {
        given:
        AnnotationMetadata metadata = define('''
@Property({ name: "prop1", value: "value1" })
@Property({ name: "prop2", value: "value2" })
@Property({ name: "prop3", value: "value3" })
''', '''
    @Property({ name: "prop2", value: "value2" })
    @Property({ name: "prop3", value: "value33" })
    @Property({ name: "prop4", value: "value4" })
    @Executable
    someMethod(): void {
    }
''').getRequiredMethod("someMethod").annotationMetadata
        def values = { List<AnnotationValue<?>> it -> it.collect { it.stringValue("name").get() + "=" + it.stringValue().get() } }

        expect:
        values(metadata.getAnnotationValuesByType(Property)) == ["prop2=value2", "prop3=value33", "prop4=value4", "prop1=value1", "prop3=value3"]
        values(metadata.getAnnotationValuesByName(Property.name)) == ["prop2=value2", "prop3=value33", "prop4=value4", "prop1=value1", "prop3=value3"]
        values(metadata.getDeclaredAnnotationValuesByName(Property.name)) == ["prop2=value2", "prop3=value33", "prop4=value4"]
        values(metadata.getDeclaredAnnotationValuesByType(Property)) == ["prop2=value2", "prop3=value33", "prop4=value4"]

        and:
        metadata.stringValue(Property).get() == "value2"
        metadata.synthesizeAnnotationsByType(Property)*.value() == ["value2", "value33", "value4", "value1", "value3"]
    }

    void "one that is written once on a parameter"() {
        given:
        BeanDefinition definition = buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Header } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
    @Executable
    test(@Header({ name: "foo", value: "bar" }) foo: string): void {
    }
}
''')

        expect:
        definition.getRequiredMethod("test", String).arguments[0].isAnnotationPresent(Header)
    }

    void "what is declared and what is there are the same where nothing is inherited: #description"() {
        given:
        String source = DECLARED + """
$decorators
@Singleton
export class Bar {
}
"""
        def probe = { AnnotationMetadata metadata ->
            [metadata.getDeclaredAnnotationValuesByName(name), metadata.getAnnotationValuesByName(name)].collect { it.collect { it.stringValue().get() } }
        }

        expect:
        buildClassElement("app", source, "Bar") { probe(it.annotationMetadata) } == [expected, expected]
        probe(buildBeanDefinition("app", "Bar", source).annotationMetadata) == [expected, expected]

        and:
        name != "app.Foo" || buildClassElement("app", source, "Bar") { ClassElement element ->
            [element.getDeclaredAnnotationValuesByName(name), element.getAnnotationValuesByName(name)]*.annotationName
        } == [[name], [name]]

        where:
        description                        | decorators               | name          || expected
        'a non-repeatable annotation'      | '@Foo("x")'              | 'app.Foo'     || ['x']
        'a repeatable written once'        | '@Q("a")'                | Q             || ['a']
        'a repeatable written twice'       | '@Q("a") @Q("b")'        | Q             || ['a', 'b']
        'a container written by hand'      | '@Qs([Q("a"), Q("b")])'  | Q             || ['a', 'b']
        'a missing annotation'             | '@Foo("x")'              | 'app.Missing' || []
        'a repeatable that is not present' | '@Foo("x")'              | Q             || []
    }

    void "a repeatable annotation is found by its name"() {
        given:
        String source = DECLARED + '''
@Singleton
@Q("a")
@Q("b")
export class Multi {
}

@Singleton
@Q("a")
export class Single {
}
'''

        expect:
        buildClassElement("app", source, "Multi") { ClassElement multi ->
            [multi.findAnnotation(Q).get(), multi.findDeclaredAnnotation(Q).get(), multi.getAnnotation(Q), multi.getDeclaredAnnotation(Q)]*.stringValue()*.get() + multi.stringValue(Q).get()
        } == ["a"] * 5

        when:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Single", source)
        Class<?> q = definition.beanType.classLoader.loadClass(Q)

        then: "by its class and by its name"
        definition.findAnnotation(q).get().stringValue().get() == "a"
        definition.findAnnotation(Q).get().stringValue().get() == "a"
        definition.findDeclaredAnnotation(Q).get().stringValue().get() == "a"
    }

    void "declared queries see a repeated decorator of a class, a field and a parameter"() {
        given:
        String source = DECLARED + '''
@Singleton
@Q("a")
@Q("b")
export class Rep {
    @Inject
    @Q("a")
    @Q("b")
    field!: Runnable;

    constructor(@Q("a") @Q("b") ctorParam: Runnable) {
    }

    @Executable
    method(@Q("a") @Q("b") methodParam: Runnable): void {
    }
}
'''
        Map<String, Object> expected = [
            hasDeclaredAnnotationQs            : true,
            hasAnnotationQs                    : true,
            annotationNamesByStereotype        : [Q],
            declaredAnnotationValuesByNameQ    : ['a', 'b'],
            annotationValuesByNameQ            : ['a', 'b'],
            declaredAnnotationNamesByStereotype: [Q],
            hasDeclaredAnnotationQ             : false,
            hasDeclaredStereotypeQ             : false,
            hasAnnotationQ                     : false,
            hasStereotypeQ                     : false,
        ]

        expect:
        buildClassElement("app", source, "Rep") { ClassElement element ->
            assert element.getDeclaredAnnotationNamesByStereotype(QS) == [QS]
            assert element.getDeclaredAnnotationNamesByStereotype('') == []
            [element, element.getEnclosedElement(ElementQuery.ALL_FIELDS.named('field')).get(), element.primaryConstructor.get().parameters[0],
             element.getEnclosedElement(ElementQuery.ALL_METHODS.named('method')).get().parameters[0]].collect { probe(it.annotationMetadata) }
        } == [expected] * 4

        when:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Rep", source)
        Class<?> q = definition.beanType.classLoader.loadClass(Q)
        List<AnnotationMetadata> metadata = [definition.annotationMetadata, definition.injectedFields[0].annotationMetadata,
                                             definition.constructor.arguments[0].annotationMetadata, definition.executableMethods[0].arguments[0].annotationMetadata]

        then:
        metadata.collect { probe(it) } == [expected] * 4
        metadata.every { it.hasDeclaredAnnotation(q) && it.hasDeclaredStereotype(q) }
    }

    void "declared queries do not see a repeated decorator that is inherited"() {
        expect:
        buildClassElement("app", DECLARED.replace('@Qualifier\n@Repeatable', '@Inherited\n@Qualifier\n@Repeatable').replace('class QsMembers', '@Inherited\nclass QsMembers') + '''
@Q("a")
@Q("b")
export class Parent {
}

@Singleton
@Named("n")
export class Child extends Parent {
}
''', "Child") { ClassElement element ->
            assert element.getAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER).contains(Q)
            assert element.getDeclaredAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER) == [AnnotationUtil.NAMED]
            true
        }
    }

    private static Map<String, Object> probe(AnnotationMetadata metadata) {
        return [
            hasDeclaredAnnotationQs            : metadata.hasDeclaredAnnotation(QS),
            hasAnnotationQs                    : metadata.hasAnnotation(QS),
            annotationNamesByStereotype        : metadata.getAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER),
            declaredAnnotationValuesByNameQ    : metadata.getDeclaredAnnotationValuesByName(Q)*.stringValue()*.get(),
            annotationValuesByNameQ            : metadata.getAnnotationValuesByName(Q)*.stringValue()*.get(),
            declaredAnnotationNamesByStereotype: metadata.getDeclaredAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER),
            hasDeclaredAnnotationQ             : metadata.hasDeclaredAnnotation(Q),
            hasDeclaredStereotypeQ             : metadata.hasDeclaredStereotype(Q),
            hasAnnotationQ                     : metadata.hasAnnotation(Q),
            hasStereotypeQ                     : metadata.hasStereotype(Q),
        ]
    }

    private BeanDefinition define(String decorators, String members = "") {
        return buildBeanDefinition("app", "Test", """
import { OneRequires, Topic, Topics, TwoRequires } from "$FIXTURES";
import { Executable, Property, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Other = annotation<{ properties: (typeof Property)[] }>();

$decorators
@Singleton
export class Test {
$members
}
""")
    }
}
