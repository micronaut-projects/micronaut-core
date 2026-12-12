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
import io.micronaut.context.annotation.ClassImport
import io.micronaut.context.annotation.Executable
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.PendingFeature

/**
 * Java classes a TypeScript source imports for processing, and classes it gives annotations: the counterpart of the
 * Java specifications of {@code @ClassImport} and of the Java and Python {@code MixinSpec}. Also the messages about
 * the internal API of the framework, of the three {@code InternalVisitor} specifications.
 */
class ClassImportSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    private void imported() {
        java('''
package imported;

public class Simple {
    private String name;
    private int age;

    public Simple(String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getAge() {
        return age;
    }

    public void setAge(int age) {
        this.age = age;
    }
}
''', '''
package imported;

public interface SimpleInterface {
    String getName();
}
''', '''
package imported;

public class Greeter {
    public String greet() {
        return "Hello";
    }
}
''', '''
package imported.first;

import jakarta.inject.Named;

@Named("first")
public class FirstBean {
}
''', '''
package imported.first;

import jakarta.inject.Named;

@Named("excluded")
@Deprecated
public class ExcludedBean {
}
''', '''
package imported.second;

@Deprecated
public class SecondBean {
}
''')
    }

    private static BeanIntrospection introspection(ClassLoader loader, String name) {
        return ((BeanIntrospectionReference) loader.loadClass(name).newInstance()).load()
    }

    void "a class that is imported is annotated and processed as one of the sources"() {
        given:
        imported()
        ApplicationContext context = buildContext('''
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Greeter, Simple, SimpleInterface } from "java:imported";

@ClassImport({ classes: [Greeter], annotate: [Singleton] })
export class Beans {
}

@ClassImport({ classes: [Simple], annotate: [Introspected] })
@ClassImport({ classes: [SimpleInterface], annotateNames: ["io.micronaut.core.annotation.Introspected"] })
export class Introspections {
}
''')

        expect: "a bean definition"
        getBean(context, "imported.Greeter").greet() == "Hello"
        getBeanDefinition(context, "imported.Greeter").isSingleton()

        and: "introspections, in the package of the class that imports"
        introspection(context.classLoader, 'app.$imported_Simple$Introspection').propertyNames as Set == ["name", "age"] as Set
        introspection(context.classLoader, 'app.$imported_SimpleInterface$Introspection').beanType.isInterface()

        cleanup:
        context.close()
    }

    void "a visitor is handed an imported class once, whoever imports it"() {
        given:
        imported()
        List<String> classes = []
        Map<String, Integer> members = [constructors: 0, fields: 0, methods: 0]
        boolean isImported = false
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                classes << element.name
                isImported = element.name == "imported.Simple"
            }

            @Override
            void visitConstructor(ConstructorElement element, VisitorContext context) {
                members.constructors += isImported ? 1 : 0
            }

            @Override
            void visitField(FieldElement element, VisitorContext context) {
                members.fields += isImported ? 1 : 0
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                members.methods += isImported ? 1 : 0
            }
        }]
        def definition = buildBeanDefinition("app", "Importer", '''
import { ClassImport, Prototype } from "java:io.micronaut.context.annotation";
import { Simple } from "java:imported";

@Prototype
@ClassImport({ classes: [Simple] })
export class Importer {
}

@Prototype
@ClassImport({ classes: [Simple] })
export class Importer2 {
}

export class Other {
}
''')

        expect:
        !definition.hasAnnotation(ClassImport)
        classes.count("imported.Simple") == 1
        classes.containsAll(["app.Importer", "app.Importer2", "app.Other"])
        members == [constructors: 1, fields: 2, methods: 4]
    }

    void "the packages of an import are filtered by annotations, and each import has its own target package"() {
        given:
        imported()
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Deprecated } from "java:java.lang";
import { Named } from "java:jakarta.inject";

@ClassImport({ packages: ["imported.first"], includedAnnotations: [Named], excludedAnnotations: [Deprecated], annotate: [Introspected], targetPackage: "app.first" })
@ClassImport({ packages: ["imported.second"], includedAnnotations: [Deprecated], targetPackage: "app.second",
    annotateNames: ["io.micronaut.core.annotation.Introspected", "io.micronaut.context.annotation.Executable"] })
export class Importer {
}
''')

        expect:
        !introspection(loader, 'app.first.$imported_first_FirstBean$Introspection').hasAnnotation(Executable)
        introspection(loader, 'app.second.$imported_second_SecondBean$Introspection').hasAnnotation(Executable)

        when:
        introspection(loader, 'app.first.$imported_first_ExcludedBean$Introspection')

        then:
        thrown(ClassNotFoundException)
    }

    void "two imports of a class are merged, and fail the build where they name different packages"() {
        given:
        imported()

        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { FirstBean } from "java:imported.first";

@ClassImport({ classes: [FirstBean], annotate: [Introspected] })
@ClassImport({ classNames: ["imported.first.FirstBean"], annotateNames: ["io.micronaut.context.annotation.Executable"] })
export class Importer {
}
''')

        then:
        introspection(loader, 'app.$imported_first_FirstBean$Introspection').hasAnnotation(Executable)

        when:
        List<String> errors = buildErrors("app", '''
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { FirstBean } from "java:imported.first";

@ClassImport({ classes: [FirstBean], annotate: [Introspected], targetPackage: "app.first" })
@ClassImport({ classNames: ["imported.first.FirstBean"], annotate: [Introspected], targetPackage: "app.second" })
export class Importer {
}
''')

        then:
        errors.any {
            it.contains("app/source.ts:8: Cannot import class [imported.first.FirstBean] into conflicting target packages [app.first] and [app.second]")
        }
    }

    void "a mixin gives a data class its annotations, of the class, of a property, of a method and of a parameter"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "MyBean", """
import { Executable, Mixin, Property } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { NotNull } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Introspected
export class MyBean {
    name = "";

    xyz(count: int): string {
        return this.name;
    }

    @NotNull
    other(): string {
        return this.name;
    }
}

$mixin
@Introspected
export class MyBeanMixin {
    @JsonProperty("hello")
    name = "";

    @Executable
    @JsonProperty("method")
    @NotNull
    xyz(@Property({ name: "mixed.argument", value: "argument" }) count: int): string {
        return "";
    }

    @Mixin.Filter({ removeAnnotations: ["jakarta.validation"] })
    @Executable
    other(): string {
        return "";
    }
}
""")
        def xyz = introspection.beanMethods.find { it.name == "xyz" }
        def other = introspection.beanMethods.find { it.name == "other" }

        expect:
        introspection.getProperty("name").get().stringValue("com.fasterxml.jackson.annotation.JsonProperty").orElse(null) == property
        xyz.stringValue("com.fasterxml.jackson.annotation.JsonProperty").orElse(null) == method
        xyz.hasStereotype("jakarta.validation.Constraint") == constrained
        xyz.arguments[0].annotationMetadata.stringValue("io.micronaut.context.annotation.Property").orElse(null) == "argument"
        !other.hasStereotype("jakarta.validation.Constraint")

        where:
        mixin                                                                                          || property | method   | constrained
        '@Mixin(MyBean)'                                                                               || "hello"  | "method" | true
        '@Mixin({ value: Object, target: "app.MyBean" })'                                              || "hello"  | "method" | true
        '@Mixin(MyBean)\n@Mixin.Filter({ includeAnnotations: ["io.micronaut"] })'                      || null     | null     | false
        '@Mixin(MyBean)\n@Mixin.Filter({ excludeAnnotations: ["jakarta.validation"] })'                || "hello"  | "method" | false
    }

    void "a mixin gives its annotations to a class of Java that is imported"() {
        given:
        imported()
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { ClassImport, Mixin } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Simple } from "java:imported";
import type { int } from "micronaut";

@Mixin(Simple)
@Introspected
export class SimpleMixin {
    @JsonProperty("hello")
    name = "";
    age: int = 0;
}

@ClassImport({ classes: [Simple] })
export class Importer {
}
''')

        expect:
        introspection(loader, 'app.$imported_Simple$Introspection').getProperty("name").get().stringValue("com.fasterxml.jackson.annotation.JsonProperty").get() == "hello"

        when: "the mixin itself is left out"
        loader.loadClass('app.$SimpleMixin$Introspection')

        then:
        thrown(ClassNotFoundException)
    }

    private List<String> internalWarnings(String method) {
        java('''
package io.micronaut.internalapi;

import io.micronaut.core.annotation.Internal;

public abstract class AbstractInternalMethodClass {
    @Internal
    public String foo() {
        return "foo";
    }
}
''', '''
package io.micronaut.internalapi;

import io.micronaut.core.annotation.Internal;

@Internal
public abstract class AbstractInternalClass {
    public String foo() {
        return "foo";
    }
}
''')
        return buildWarnings("app", """
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { AbstractInternalMethodClass } from "java:io.micronaut.internalapi";

@Controller("/test")
export class TestController extends AbstractInternalMethodClass {
    @Get("/getMethod")
    getMethod(argument: string): string {
        return "";
    }
    $method
}
""").findAll { it.contains("internal") }
    }

    void "a class is warned about where it overrides an internal method of the framework"() {
        given:
        List<String> warnings = internalWarnings('override foo(): string {\n        return "";\n    }')

        expect:
        warnings.any { it.startsWith("app/source.ts:11: Element extends or implements an internal or experimental Micronaut API") }
        warnings.any { it.contains("Overriding an internal Micronaut API may result in breaking changes") }

        and: "an internal class is not declared to TypeScript at all"
        buildErrors("app", '''
import { AbstractInternalClass } from "java:io.micronaut.internalapi";

export class Extending extends AbstractInternalClass {
}
''').any { it.contains("TS2724") || it.contains("TS2305") }
    }

    @PendingFeature(reason = "A method a class inherits from a Java class is owned by the Java class and not by the TypeScript one, so the visitor takes it for a method of the class")
    void "a class that inherits an internal method is not warned about"() {
        expect:
        internalWarnings("").empty
    }
}
