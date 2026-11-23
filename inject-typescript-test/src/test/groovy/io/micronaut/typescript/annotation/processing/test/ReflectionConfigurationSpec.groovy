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

import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.AnnotationValueProvider
import io.micronaut.core.annotation.ReflectionConfig
import io.micronaut.core.annotation.TypeHint.AccessType
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.graal.GraalReflectionConfigurer
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.beans.visitor.IntrospectionReflectionConfig

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * The reflection a native image is configured for, where a class written in TypeScript asks for it.
 */
class ReflectionConfigurationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Introspected, ReflectionConfig, ReflectiveAccess, TypeHint } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";
'''

    private GraalReflectionConfigurer configurer(String name, String source) {
        ClassLoader classLoader = buildTypeScriptClassLoader("app", IMPORTS + source)
        return (GraalReflectionConfigurer) classLoader.loadClass('app.$' + name + GraalReflectionConfigurer.CLASS_SUFFIX).newInstance()
    }

    private List<AnnotationValue<ReflectionConfig>> configurations(String name, String source) {
        return configurer(name, source).annotationMetadata.getAnnotationValuesByType(ReflectionConfig)
    }

    void "a class that asks for nothing has no configuration"() {
        when:
        configurer("Test", '''
@Introspected
export class Test {
}
''')

        then:
        thrown(ClassNotFoundException)
    }

    void "the introspection of data reads no member by reflection, and so configures none: #what"() {
        given:
        ClassLoader classLoader = buildTypeScriptClassLoader("app", IMPORTS + """
export class Parent {
    private inherited = "";

    getInherited(): string {
        return this.inherited;
    }
}

$decorator
export class Child extends Parent {
    private code = "";
    open: int = 0;

    getCode(): string {
        return this.code;
    }
}
""")
        BeanIntrospection introspection = (BeanIntrospection) classLoader.loadClass('app.$Child$Introspection').newInstance()

        expect: "the private fields stay in JavaScript, and data cannot extend a Java class, which could have some"
        introspection.propertyNames.toList() == ["open"]
        introspection.beanProperties.collectMany { it.members }.isEmpty() != decorator.contains("members")
        introspection.beanProperties.collectMany { it.members }.findAll { it.reflectionRequired }.isEmpty()

        when:
        classLoader.loadClass('app.$Child$Introspection' + GraalReflectionConfigurer.CLASS_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        where:
        what                           | decorator
        "public fields"                | "@Introspected"
        "fields of any visibility"     | "@Introspected({ accessKind: Introspected.AccessKind.FIELD, visibility: Introspected.Visibility.ANY })"
        "with the members of each one" | "@Introspected({ members: true })"
    }

    void "a parameter type is named the way Class.forName loads it"() {
        given:
        java('''
package beside;

public interface Taker {
    void take(String plain, String[] names, int[][] grid);
}
''')
        def names = { String method ->
            buildClassElement("app", '''
import type { Taker } from "java:beside";
import type { int } from "micronaut";

export class Arrays implements Taker {
    take(plain: string, names: string[], grid: int[][]): void {
    }

    own(plain: string, names: string[], grid: int[][]): void {
    }
}
''', "Arrays") { ClassElement type ->
                type.getEnclosedElement(ElementQuery.ALL_METHODS.named(method)).get().parameters
                    .collect { IntrospectionReflectionConfig.binaryName(it.type) }
            }
        }

        expect: "an array of TypeScript is an array of Java where the method is one of a Java interface"
        names("take") == ["java.lang.String", "[Ljava.lang.String;", "[[I"]

        and: "and a list anywhere else"
        names("own") == ["java.lang.String", "java.util.List", "java.util.List"]
    }

    void "a type hint names classes and the names of types"() {
        when: "a class"
        def configs = configurations("Test", '''
export class Bar {
}

@TypeHint(Bar)
export class Test {
}
''')

        then:
        configs*.stringValue("type")*.get() == ["app.Bar"]
        configs[0].enumValues("accessType", AccessType) == [AccessType.ALL_DECLARED_CONSTRUCTORS] as AccessType[]

        when: "a class and a name"
        configs = configurations("Test", '''
export class Bar {
}

@TypeHint({ value: Bar, typeNames: "java.lang.String" })
export class Test {
}
''')

        then:
        configs.size() == 2
        configs.every { it.enumValues("accessType", AccessType) == [AccessType.ALL_DECLARED_CONSTRUCTORS] as AccessType[] }
        configs.any { it.stringValue("type").get() == "app.Bar" }
        configs.any { it.classValue("type").orElse(null) == String }

        when: "with an access type"
        configs = configurations("Test", '''
export class Bar {
}

@TypeHint({ value: [Bar], accessType: TypeHint.AccessType.ALL_PUBLIC_METHODS })
export class Test {
}
''')

        then:
        configs*.stringValue("type")*.get() == ["app.Bar"]
        configs[0].enumValues("accessType", AccessType) == [AccessType.ALL_PUBLIC_METHODS] as AccessType[]
    }

    void "a reflection configuration names a class, its access and its methods"() {
        when:
        def configs = configurations("Test", '''
export class Bar {
}

@ReflectionConfig({
    type: Bar,
    accessType: TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS,
    methods: ReflectionConfig.ReflectiveMethodConfig({ name: "foo" })
})
export class Test {
}
''')

        then:
        configs[0].stringValue("type").get() == "app.Bar"
        configs[0].enumValues("accessType", AccessType) == [AccessType.ALL_DECLARED_CONSTRUCTORS] as AccessType[]
        configs[0].getAnnotations("methods")*.stringValue("name")*.get() == ["foo"]
    }

    void "methods and the fields of data are reached by reflection"() {
        when:
        def configs = configurations("Test", '''
@Introspected
export class Test {
    @ReflectiveAccess
    name = "";

    @ReflectiveAccess
    getFoo(): string {
        return this.name;
    }
}
''')

        then:
        configs[0].stringValue("type").get() == "app.Test"
        configs[0].enumValues("accessType", AccessType) == [] as AccessType[]
        configs[0].getAnnotations("methods")*.stringValue("name")*.get() == ["getFoo"]
        configs[0].getAnnotations("fields")*.stringValue("name")*.get() == ["name"]
    }

    void "methods of a class and of the one it extends are reached by reflection"() {
        when:
        def configs = configurations("HTTPCheck", '''
@Introspected
export abstract class NewCheck {
    protected status = "";

    @ReflectiveAccess
    putStatus(status: string): void {
        this.status = status;
    }
}

@Introspected
export class HTTPCheck extends NewCheck {
    private interval = "";

    @ReflectiveAccess
    putInterval(interval: string): void {
        this.interval = interval;
    }
}
''')
        def check = configs.find { it.stringValue("type").get() == "app.HTTPCheck" }
        def base = configs.find { it.stringValue("type").get() == "app.NewCheck" }

        then:
        check.enumValues("accessType", AccessType) == [] as AccessType[]
        check.getAnnotations("methods")*.stringValue("name")*.get() == ["putInterval"]
        check.getAnnotations("methods")[0].classValues("parameterTypes") == [String] as Class[]
        base.enumValues("accessType", AccessType) == [] as AccessType[]
        base.getAnnotations("methods")*.stringValue("name")*.get() == ["putStatus"]
        base.getAnnotations("methods")[0].classValues("parameterTypes") == [String] as Class[]
    }

    void "a class is reached by reflection as a whole"() {
        when:
        def configs = configurations("Test", '''
@ReflectiveAccess
export class Test {
}
''')

        then:
        configs[0].stringValue("type").get() == "app.Test"
        configs[0].enumValues("accessType", AccessType) as Set == [AccessType.ALL_PUBLIC_METHODS, AccessType.ALL_DECLARED_CONSTRUCTORS, AccessType.ALL_DECLARED_FIELDS] as Set
        configs[0].getAnnotations("methods")*.stringValue("name")*.get() == ["<init>"]
    }

    void "what Micronaut injects into a class is reached without reflection, private or not"() {
        when: "the Java type of the class has a public member for each"
        configurer("Test", '''
@Singleton
export class Test {
    @Inject
    private name!: Other;

    @Inject
    private setFoo(other: Other): void {
    }
}

@Singleton
export class Other {
}
''')

        then:
        thrown(ClassNotFoundException)
    }

    void "what Micronaut injects into the Java class a class extends is reached by reflection where it is not public"() {
        given:
        java('''
package beside;

import io.micronaut.context.BeanContext;
import jakarta.inject.Inject;

public class TestParent {
    @Inject
    BeanContext packagePrivateField;

    @Inject
    private BeanContext privateField;

    @Inject
    void packagePrivateMethod(BeanContext context) {
    }

    @Inject
    private void privateMethod(BeanContext context) {
    }
}
''')

        when:
        def configs = configurations("Test", '''
import { TestParent } from "java:beside";

@Singleton
export class Test extends TestParent {
}
''')

        then:
        configs[0].stringValue("type").get() == "beside.TestParent"
        configs[0].enumValues("accessType", AccessType) == [] as AccessType[]
        configs[0].getAnnotations("methods")*.stringValue("name")*.get().sort() == ["packagePrivateMethod", "privateMethod"]
        configs[0].getAnnotations("fields")*.stringValue("name")*.get().sort() == ["packagePrivateField", "privateField"]
    }

    void "a dynamic proxy of an interface, and of a class by its own hint"() {
        when:
        def configs = configurations("Foobar", '''
export interface Bar {
    bar(): string;
}

@TypeHint({ value: Bar, accessType: TypeHint.AccessType.DYNAMIC_PROXY })
export class Foobar {
}
''')

        then:
        configs[0].stringValue("type").get() == "app.Bar"
        configs[0].enumValues("accessType", AccessType) == [AccessType.DYNAMIC_PROXY] as AccessType[]

        when:
        configs = configurations("Foobar", '''
@TypeHint({ accessType: TypeHint.AccessType.DYNAMIC_PROXY })
export class Foobar {
}
''')

        then:
        configs[0].stringValue("type").get() == "app.Foobar"
        configs[0].enumValues("accessType", AccessType) == [AccessType.DYNAMIC_PROXY] as AccessType[]
    }

    void "the proxies of annotations are the pairs that are created when they are synthesized"() {
        when:
        def context = configured('''
export const Guarded = annotation<{ value?: string; max?: number }>();

@ReflectionConfig({ type: Guarded, accessType: TypeHint.AccessType.DYNAMIC_PROXY })
export class Test {
}
''')
        def guarded = context.findClassByName("app.Guarded")

        then:
        context.proxies == [[guarded], [guarded, AnnotationValueProvider]]

        when: "a repeatable annotation and its container"
        context = configured('''
import { Repeatable } from "java:java.lang.annotation";

class RolesMembers {
    declare value: (typeof Role)[];
}
export const Roles = annotation(RolesMembers);

@Repeatable(Roles)
class RoleMembers {
    declare value: string;
}
export const Role = annotation(RoleMembers);

@ReflectionConfig({ type: Role, accessType: TypeHint.AccessType.DYNAMIC_PROXY })
@ReflectionConfig({ type: Roles, accessType: TypeHint.AccessType.DYNAMIC_PROXY })
export class Test {
}
''')

        then:
        context.proxies.contains([context.findClassByName("app.Role"), AnnotationValueProvider])
        context.proxies.contains([context.findClassByName("app.Roles"), AnnotationValueProvider])

        when: "an interface has itself alone"
        context = configured('''
export interface Bar {
    bar(): string;
}

@ReflectionConfig({ type: Bar, accessType: TypeHint.AccessType.DYNAMIC_PROXY })
export class Test {
}
''')

        then:
        context.proxies == [[context.findClassByName("app.Bar")]]

        when: "and an annotation that asks for something else has none"
        context = configured('''
export const Guarded = annotation();

@ReflectionConfig({ type: Guarded, accessType: TypeHint.AccessType.ALL_DECLARED_METHODS })
export class Test {
}
''')

        then:
        context.proxies.isEmpty()
    }

    private RecordingContext configured(String source) {
        GraalReflectionConfigurer configurer = configurer("Test", source)
        def context = new RecordingContext(configurer.getClass().classLoader)
        configurer.configure(context)
        return context
    }

    private static class RecordingContext implements GraalReflectionConfigurer.ReflectionConfigurationContext {
        final List<List<Class<?>>> proxies = []
        private final ClassLoader classLoader

        RecordingContext(ClassLoader classLoader) {
            this.classLoader = classLoader
        }

        @Override
        Class<?> findClassByName(String name) {
            try {
                return classLoader.loadClass(name)
            } catch (ClassNotFoundException e) {
                return null
            }
        }

        @Override
        void register(Class<?>... types) {
        }

        @Override
        void register(Method... methods) {
        }

        @Override
        void register(Field... fields) {
        }

        @Override
        void register(Constructor<?>... constructors) {
        }

        @Override
        void registerDynamicProxy(Class<?>... interfaces) {
            proxies.add(interfaces.toList())
        }
    }
}
