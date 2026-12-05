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
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.DefaultImplementation
import io.micronaut.context.annotation.EachBean
import io.micronaut.context.annotation.Executable
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requirements
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValueProvider
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.DefaultAnnotationMetadata
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.CachePut
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.CachePuts
import jakarta.inject.Named

/**
 * What a class, a method and a parameter inherit of the annotations of the class that is extended, of the method that is
 * overridden and of the interface that is implemented, and what is theirs alone.
 */
class AnnotationInheritanceSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around } from "java:io.micronaut.aop";
import { Bean, EachBean, Executable, Factory, Primary, Prototype, Requires } from "java:io.micronaut.context.annotation";
import { Inherited } from "java:java.lang.annotation";
import type { ExecutorService } from "java:java.util.concurrent";
import { Named, Qualifier, Scope, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
'''

    void "a scope, a qualifier and a requirement of a class are declared"() {
        given:
        BeanDefinition definition = define("Test", '''
@Singleton
@Named("test")
@Requires({ property: "foo.bar" })
export class Test {
}
''')

        expect:
        definition.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        definition.hasDeclaredAnnotation(AnnotationUtil.NAMED)
        definition.hasDeclaredStereotype(AnnotationUtil.SCOPE)
        definition.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)
        definition.hasAnnotation(AnnotationUtil.SINGLETON)
        definition.hasAnnotation(AnnotationUtil.NAMED)
        definition.hasStereotype(AnnotationUtil.SCOPE)
        definition.hasStereotype(AnnotationUtil.QUALIFIER)
        !definition.hasStereotype(Primary)
        definition.isSingleton()
        definition.scopeName.get() == AnnotationUtil.SINGLETON
        definition.declaredQualifier == Qualifiers.byName("test")
        definition.getDeclaredAnnotationValuesByType(Requires).size() == 1

        when:
        Named named = definition.synthesize(Named, "jakarta.inject.Named")

        then:
        named.toString() == "@jakarta.inject.Named(value=test)"
        named.value() == "test"
        definition.synthesizeDeclared(Named, "jakarta.inject.Named").value() == "test"
        named instanceof AnnotationValueProvider
        named.annotationValue()
    }

    void "a factory method has the requirements of its factory, and not those of the method it overrides"() {
        given:
        BeanDefinition definition = factoryDefinition('''
@Factory
@Requires({ property: "parent.bar" })
export class ParentFactory {
    @Requires({ property: "parent.method.bar" })
    @Singleton
    test(): Test {
        return new Test();
    }
}

@Factory
@Requires({ property: "test.bar" })
export class TestFactory extends ParentFactory {
    @Bean
    @Requires({ property: "test.method.bar" })
    override test(): Test {
        return new Test();
    }
}
''')

        expect:
        !definition.scopeName.isPresent()
        definition.getAnnotationValuesByType(Requires)*.stringValue("property")*.get() as Set == ["test.method.bar", "test.bar"] as Set
    }

    void "what is not inherited makes no bean of a class"() {
        expect:
        define("Test", '''
@Singleton
@Named("test")
@Requires({ property: "foo.bar" })
export class Parent {
}

export class Test extends Parent {
}
''') == null

        and: "nor of what a factory method returns"
        factoryDefinition('''
@Factory
export class ParentFactory {
    @Singleton
    @Named("test")
    @Requires({ property: "foo.bar" })
    test(): Test {
        return new Test();
    }
}

@Factory
export class TestFactory extends ParentFactory {
    override test(): Test {
        return new Test();
    }
}
''') == null
    }

    void "a scope, a qualifier and a requirement are not inherited: #kind"() {
        given:
        BeanDefinition definition = kind == "by a class" ? define("Test", source) : factoryDefinition(source)

        expect:
        definition.hasDeclaredAnnotation(Prototype)
        definition.declaredAnnotationNames == [Prototype.name] as Set
        definition.hasDeclaredStereotype(AnnotationUtil.SCOPE)
        !definition.hasDeclaredAnnotation(AnnotationUtil.NAMED)
        !definition.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)
        !definition.hasAnnotation(AnnotationUtil.NAMED)
        !definition.hasAnnotation(AnnotationUtil.QUALIFIER)
        definition.scopeName.get() == Prototype.name
        !definition.isSingleton()
        definition.declaredQualifier == null
        !definition.hasAnnotation(Requirements)
        definition.getDeclaredAnnotationValuesByType(Requires).size() == 0

        where:
        kind << ["by a class", "by a factory method"]
        source << ['''
@Singleton
@Named("test")
@Requires({ property: "foo.bar" })
export class Parent {
}

@Prototype
export class Test extends Parent {
}
''', '''
@Factory
export class ParentFactory {
    @Singleton
    @Named("test")
    @Requires({ property: "foo.bar" })
    test(): Test {
        return new Test();
    }
}

@Factory
export class TestFactory extends ParentFactory {
    @Prototype
    override test(): Test {
        return new Test();
    }
}
''']
    }

    void "advice is inherited where its annotation is: #kind"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
const Mutating = annotation<{ value: string }>($stereotypes);

@Singleton
@Named("test")
@Requires({ property: "foo.bar" })
$onClass
export class Parent {
    $onMethod
    test(): void {
    }
}

@Prototype
export class Test extends Parent {
    $overridden
}
""")
        def bean = getBean(context, "app.Test")

        expect:
        (bean instanceof Intercepted) == advised
        !bean.is(getBean(context, "app.Test"))

        cleanup:
        context.close()

        where:
        kind                                | stereotypes         | onClass             | onMethod            | overridden                  | advised
        "not of a class"                    | "Around"            | '@Mutating("test")' | ""                  | ""                          | false
        "of a class"                        | "Around, Inherited" | '@Mutating("test")' | ""                  | ""                          | true
        "not of a method that is overridden" | "Around"           | ""                  | '@Mutating("test")' | "override test(): void { }" | false
        "of a method that is overridden"    | "Around, Inherited" | ""                  | '@Mutating("test")' | "override test(): void { }" | true
    }

    void "the stereotypes of an annotation that is inherited are, and are not declared: #kind"() {
        given:
        BeanDefinition definition = kind == "by a class" ? define("Test", source) : factoryDefinition(source)

        expect:
        definition.hasAnnotation("app.MyAnn")
        !definition.hasDeclaredAnnotation("app.MyAnn")

        and:
        definition.hasStereotype(AnnotationUtil.SINGLETON)
        definition.hasStereotype(AnnotationUtil.SCOPE)
        !definition.hasDeclaredStereotype(AnnotationUtil.SINGLETON)
        !definition.hasDeclaredStereotype(AnnotationUtil.SCOPE)
        !definition.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)

        and:
        definition.hasStereotype(AnnotationUtil.NAMED)
        definition.hasStereotype(AnnotationUtil.QUALIFIER)
        !definition.hasDeclaredAnnotation(AnnotationUtil.NAMED)
        !definition.hasDeclaredAnnotation(AnnotationUtil.QUALIFIER)
        !definition.hasDeclaredStereotype(AnnotationUtil.NAMED)
        !definition.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)

        and:
        definition.declaredQualifier == Qualifiers.byName("test")
        definition.scopeName.get() == AnnotationUtil.SINGLETON
        definition.isSingleton()
        definition.getAnnotationValuesByType(Requires).size() == 1
        definition.getDeclaredAnnotationValuesByType(Requires).size() == 0

        where:
        kind << ["by a class", "by a factory method"]
        source << ['''
export const MyAnn = annotation(Singleton, Named("test"), Requires({ property: "foo.bar" }), Inherited);

@MyAnn
export class Parent {
}

export class Test extends Parent {
}
''', '''
export const MyAnn = annotation(Singleton, Named("test"), Requires({ property: "foo.bar" }), Inherited);

@Factory
export class ParentFactory {
    @MyAnn
    @Bean
    test(): Test {
        return new Test();
    }
}

@Factory
export class TestFactory extends ParentFactory {
    @Bean
    override test(): Test {
        return new Test();
    }
}
''']
    }

    void "what a class declares comes before what it inherits"() {
        given:
        BeanDefinition definition = define("Test", '''
export const MyAnn = annotation(Singleton, Named("test"), Requires({ property: "foo.bar" }), Inherited);

@MyAnn
export class Parent {
}

@Prototype
@Requires({ property: "another.bar" })
@Named("other")
export class Test extends Parent {
}
''')

        expect:
        definition.hasAnnotation("app.MyAnn")
        !definition.hasDeclaredAnnotation("app.MyAnn")
        definition.hasStereotype(AnnotationUtil.SINGLETON)
        definition.hasStereotype(AnnotationUtil.SCOPE)
        !definition.hasDeclaredStereotype(AnnotationUtil.SINGLETON)
        definition.hasDeclaredStereotype(AnnotationUtil.SCOPE)
        definition.hasDeclaredAnnotation(AnnotationUtil.NAMED)
        definition.hasDeclaredStereotype(AnnotationUtil.NAMED)
        definition.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)
        definition.declaredQualifier == Qualifiers.byName("other")
        definition.scopeName.get() == Prototype.NAME
        !definition.isSingleton()
        definition.stringValue(AnnotationUtil.NAMED).get() == "other"
        definition.getAnnotationValuesByType(Requires).size() == 2
        definition.getDeclaredAnnotationValuesByType(Requires).size() == 1
    }

    void "a scope and a qualifier that are inherited are not declared: #kind"() {
        given:
        BeanDefinition definition = kind == "by a class" ? define("Test", source) : factoryDefinition(source)

        expect:
        definition.hasAnnotation("app.MyQ")
        definition.hasAnnotation("app.MyS")
        !definition.hasDeclaredAnnotation("app.MyQ")
        !definition.hasDeclaredAnnotation("app.MyS")

        and:
        definition.hasStereotype(AnnotationUtil.SCOPE)
        definition.hasStereotype(AnnotationUtil.QUALIFIER)
        !definition.hasDeclaredStereotype(AnnotationUtil.SCOPE)
        !definition.hasDeclaredStereotype(AnnotationUtil.QUALIFIER)
        !definition.hasDeclaredAnnotation(AnnotationUtil.SCOPE)
        !definition.hasDeclaredAnnotation(AnnotationUtil.QUALIFIER)
        !definition.hasAnnotation(AnnotationUtil.SCOPE)
        !definition.hasAnnotation(AnnotationUtil.QUALIFIER)

        and:
        definition.declaredQualifier.toString() == "@MyQ"
        definition.scopeName.get() == "app.MyS"
        definition.getDeclaredAnnotationValuesByType(Requires).size() == 0
        definition.getAnnotationValuesByType(Requires).size() == 0

        where:
        kind << ["by a class", "by a factory method"]
        source << ['''
export const MyQ = annotation(Inherited, Qualifier);
export const MyS = annotation(Inherited, Scope);

@MyQ
@MyS
@Requires({ property: "foo.bar" })
export class Parent {
}

export class Test extends Parent {
}
''', '''
export const MyQ = annotation(Inherited, Qualifier);
export const MyS = annotation(Inherited, Scope);

@Factory
export class ParentFactory {
    @MyQ
    @MyS
    @Requires({ property: "foo.bar" })
    @Bean
    test(): Test {
        return new Test();
    }
}

@Factory
export class TestFactory extends ParentFactory {
    @Bean
    override test(): Test {
        return new Test();
    }
}
''']
    }

    void "a default implementation is inherited, and not declared"() {
        given:
        BeanDefinition definition = define("TestImpl", '''
import { DefaultImplementation } from "java:io.micronaut.context.annotation";

@DefaultImplementation(TestImpl)
export abstract class Test {
}

@Prototype
export class TestImpl extends Test {
}
''')

        expect:
        definition.hasAnnotation(DefaultImplementation)
        !definition.hasDeclaredAnnotation(DefaultImplementation)
        definition.defaultImplementation.name == "app.TestImpl"
    }

    void "what a factory method makes has the annotations of the factory and of the type"() {
        given:
        java('''
package beside;

import jakarta.inject.Singleton;

@Singleton
public interface Foo extends Bar {
}
''', '''
package beside;

import jakarta.inject.Singleton;

@Singleton
public interface Bar {
}
''')
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", IMPORTS + '''
import type { Bar, Foo } from "java:beside";

export class Own {
}

@Factory
export class Test {
    @EachBean(Test)
    @Bean({ preDestroy: "shutdown" })
    executorService(test: Test): ExecutorService {
        throw new Error();
    }

    @Bean
    foo(): Foo {
        throw new Error();
    }

    @Bean
    bar(): Bar {
        throw new Error();
    }
}
''')
        BeanDefinition service = definitions['$Test$ExecutorService0$Definition']

        expect:
        service.hasStereotype(Factory)
        !service.hasDeclaredAnnotation(Factory)
        !service.hasDeclaredAnnotation(AnnotationUtil.SINGLETON)
        service.hasDeclaredAnnotation(Bean)
        service.hasDeclaredAnnotation(EachBean)

        and:
        definitions.findAll { it.key.startsWith('$Test$Foo') || it.key.startsWith('$Test$Bar') }.size() == 2
        definitions.findAll { it.key.startsWith('$Test$Foo') || it.key.startsWith('$Test$Bar') }.values().every {
            it.hasAnnotation(AnnotationUtil.SINGLETON) && it.hasDeclaredAnnotation(Bean)
        }
    }

    void "a member that is another name for another, of one annotation and of a repeated one"() {
        given:
        BeanDefinition one = define("Test", cachePuts('@CachePut("test")'))
        BeanDefinition two = define("Test", cachePuts('@CachePut("test")\n@CachePut("blah")'))

        expect:
        one.synthesize(CachePut).value() == ["test"] as String[]
        one.synthesize(CachePut).cacheNames() == ["test"] as String[]
        two.synthesize(CachePuts).value()*.value() == [["test"] as String[], ["blah"] as String[]]
        two.synthesize(CachePuts).value()*.cacheNames() == [["test"] as String[], ["blah"] as String[]]
    }

    void "a class that inherits no annotation shares what is declared and what is there"() {
        given:
        AnnotationMetadata alone = define("Test", '''
export const Marker = annotation<{ value?: string }>();

@Singleton
@Marker("type")
export class Test {
}
''').annotationMetadata.targetAnnotationMetadata
        AnnotationMetadata inheriting = define("Test", '''
class MarkerMembers {
    value?: string;
}
export const Marker = annotation<{ value?: string }>(Inherited);

@Marker("parent")
export class Parent {
}

@Singleton
export class Test extends Parent {
}
''').annotationMetadata.targetAnnotationMetadata

        expect:
        alone instanceof DefaultAnnotationMetadata
        alone.declaredMetadata.is(alone)
        alone.stringValue("app.Marker").get() == "type"
        alone.hasDeclaredAnnotation("app.Marker")
        alone.hasStereotype("jakarta.inject.Scope")
        alone.hasDeclaredStereotype("jakarta.inject.Scope")

        and:
        inheriting.hasAnnotation("app.Marker")
        !inheriting.hasDeclaredAnnotation("app.Marker")
        !inheriting.declaredMetadata.is(inheriting)
        !inheriting.declaredMetadata.hasAnnotation("app.Marker")
    }

    private BeanDefinition define(String name, String source) {
        return buildBeanDefinition("app", name, IMPORTS + source)
    }

    private BeanDefinition factoryDefinition(String source) {
        return buildBeanDefinitions("app", IMPORTS + '\nexport class Test {\n}\n' + source)['$TestFactory$Test0$Definition']
    }

    private static String cachePuts(String decorators) {
        return """
import { CachePut } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";

@Singleton
$decorators
export class Test {
}
"""
    }
}
