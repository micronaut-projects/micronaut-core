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

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.compiler.TypeScriptModel

/**
 * What a visitor of TypeScript classes asks its context for, and the members of the Java types the classes extend and
 * implement.
 */
class VisitorContextSpec extends AbstractTypeScriptTypeElementSpec {

    private List<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    // the visitors run over the Java types that stand for the TypeScript ones too
    private static boolean declaredInTypeScript(ClassElement element) {
        return element.nativeType instanceof TypeScriptModel.Type
    }

    private void visitClasses(Closure<?> closure) {
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            TypeElementVisitor.VisitorKind getVisitorKind() {
                return TypeElementVisitor.VisitorKind.ISOLATING
            }

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (declaredInTypeScript(element)) {
                    closure.call(element, context)
                }
            }
        }]
    }

    void "a type of the sources is found by its name"() {
        given:
        Map<String, ClassElement> found = [:]
        visitClasses { ClassElement element, VisitorContext context ->
            ["Level", "Mode", "Shelf", "Book", "Named"].each { found[it] = context.getClassElement("app." + it).orElse(null) }
            found["String"] = context.getClassElement(String).get()
            found["Missing"] = context.getClassElement("app.Missing").orElse(null)
        }

        when:
        buildTypeScriptClassLoader("app", '''
import { Singleton } from "java:jakarta.inject";

export enum Level {
    Low = "low",
    High = "high"
}

export type Mode = "fast" | "very-slow";

export interface Book {
    title: string;
}

export interface Named {
    name(): string;
}

@Singleton
export class Shelf {
    find(mode: Mode): Book {
        return { title: mode };
    }
}
''')

        then:
        found["Level"].enum
        (found["Level"] as EnumElement).values() == ["LOW", "HIGH"]
        found["Mode"].enum
        (found["Mode"] as EnumElement).values() == ["FAST", "VERY_SLOW"]
        found["Shelf"].hasStereotype("jakarta.inject.Singleton")
        !found["Shelf"].enum
        found["Book"].beanProperties*.name == ["title"]
        found["Named"].interface
        found["String"].name == "java.lang.String"
        found["Missing"] == null
    }

    void "the types of a package are found, all of them or by an annotation they carry"() {
        given:
        java('''
package app;

@jakarta.inject.Singleton
public class FromJava {
}
''')
        List<String> all = []
        List<String> singletons = []
        List<ClassElement> elements = []
        visitClasses { ClassElement element, VisitorContext context ->
            all = context.getClassElements("app", "*")*.name
            singletons = context.getClassElements("app", "jakarta.inject.Singleton")*.name
            elements = context.getClassElements("app", "*").toList()
        }

        when:
        buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

export enum Level {
    Low = "low",
    High = "high"
}

@Singleton
export class Shelf {
    level(): Level {
        return Level.Low;
    }
}

export class Plain {
}

@Introspected
export class Volume {
    title: string = "";
}
''')

        then: "the types that somebody declared, and none that the build writes to convert to them"
        all.toSorted() == ["app.FromJava", "app.Level", "app.Plain", "app.Shelf", "app.Volume"]
        singletons.toSorted() == ["app.FromJava", "app.Shelf"]
        elements.find { it.name == "app.Level" }.enum
        declaredInTypeScript(elements.find { it.name == "app.Shelf" })
    }

    void "files are written for elements, one of which has no element of the compiler"() {
        given:
        visitClasses { ClassElement element, VisitorContext context ->
            context.visitMetaInfFile("test/originating.txt", ClassElement.of(String), element).ifPresent { file ->
                file.openWriter().withCloseable { it.write(element.name) }
            }
            context.visitServiceDescriptor("test.Service", "test.Implementation", ClassElement.of(String))
        }

        when:
        Map<String, byte[]> output = buildOutput("example", "export class Foo {}")

        then:
        new String(output["META-INF/test/originating.txt"]) == "example.Foo"
        output.containsKey("META-INF/micronaut/test.Service/test.Implementation")
    }

    void "a bean definition that cannot be written is an error of the build, with the position of its class"() {
        given:
        visitClasses { ClassElement element, VisitorContext context ->
            if (element.name == "writefailure.Taken") {
                context.visitClass('writefailure.$Taken$Definition', element).close()
            }
        }

        expect:
        buildErrors("writefailure", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Taken {
}
''').any { it.startsWith("writefailure/source.ts:5: ") && it.contains('writefailure.$Taken$Definition') }
    }

    void "visitors run in their order, each over the classes of a source"() {
        given:
        List<String> visited = []
        def visitor = { int order ->
            new TypeElementVisitor<Object, Object>() {
                @Override
                int getOrder() {
                    return order
                }

                @Override
                TypeElementVisitor.VisitorKind getVisitorKind() {
                    return TypeElementVisitor.VisitorKind.ISOLATING
                }

                @Override
                void visitClass(ClassElement element, VisitorContext context) {
                    if (declaredInTypeScript(element)) {
                        visited.add(order + " " + element.name)
                    }
                }
            }
        }
        visitors = [visitor(1), visitor(3), visitor(2)]

        when:
        buildTypeScriptClassLoader("vis", '''
export class MyBean1 {}
export class MyBean2 {}
export class MyBean3 {}
''')

        then:
        visited == ["3 vis.MyBean1", "3 vis.MyBean2", "3 vis.MyBean3", "2 vis.MyBean1", "2 vis.MyBean2", "2 vis.MyBean3",
                    "1 vis.MyBean1", "1 vis.MyBean2", "1 vis.MyBean3"]
    }

    void "a default method inherited through a sub-interface has the interface that declares it, and overrides nothing"() {
        given:
        java('''
package beside;

public interface Base {
    default String greet() {
        return "hello";
    }
}
''', '''
package beside;

public interface Sub extends Base {
}
''')

        expect:
        buildClassElement("app", '''
import { Sub } from "java:beside";

export class Impl implements Sub.Required {
}
''', "Impl") { ClassElement element ->
            def method = element.getEnclosedElements(ElementQuery.ALL_METHODS.named("greet")).first()
            [element.name, method.declaringType.name, method.overriddenMethods.isEmpty()]
        } == ["app.Impl", "beside.Base", true]
    }

    void "the methods of a Java interface keep their nullability"() {
        given:
        java('''
package beside;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public interface Greeter {
    @NonNull String greet(@Nullable String name, @NonNull String greeting);

    @Nullable
    default String describe(@Nullable String name, @NonNull Integer count) {
        return name == null ? null : name + count;
    }
}
''')
        String source = '''
import { Greeter } from "java:beside";
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export interface InheritingGreeter extends Greeter {
    other(): string;
}

@Singleton
@Executable
export class ScriptGreeter implements Greeter.Required {
    greet(name: string | null, greeting: string): string {
        return greeting + " " + (name ?? "nobody");
    }
}
'''
        def state = { element -> element.isNullable() ? "nullable" : "present" }

        def methods = { ClassElement element ->
            element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance()).findAll { it.name in ["greet", "describe"] }.collectEntries { method ->
                [method.name, method.parameters.collect { it.name + ":" + state(it) } + ["return:" + state(method)]]
            }
        }

        when:
        Map<String, List<String>> nullability = buildClassElement("app", source, "ScriptGreeter", methods)
        Map<String, List<String>> inherited = buildClassElement("app", source, "InheritingGreeter", methods)

        then: "TypeScript says of a type that it may be null, and nothing of one that may not"
        nullability["greet"] == ["name:nullable", "greeting:present", "return:present"]
        nullability["describe"].collect { it.split(":")[1] } == ["nullable", "present", "nullable"]
        ["greet", "describe"].every { name -> inherited[name].collect { it.split(":")[1] } == nullability[name].collect { it.split(":")[1] } }

        when:
        def context = buildContext(source)
        def definition = getBeanDefinition(context, "app.ScriptGreeter")
        def bean = getBean(context, "app.ScriptGreeter")
        def greet = definition.findMethod("greet", String, String).get()
        def describe = definition.findMethod("describe", String, Integer).get()

        then:
        greet.arguments*.isNullable() == [true, false]
        greet.invoke(bean, null, "Hello") == "Hello nobody"
        describe.arguments*.isNullable() == [true, false]
        describe.returnType.asArgument().isNullable()
        describe.invoke(bean, null, 1) == null
        describe.invoke(bean, "a", 1) == "a1"

        cleanup:
        context?.close()
    }

    void "the fields of the Java class a class extends have their modifiers"() {
        given:
        java('''
package beside;

public class JavaFields {
    public static final String CONSTANT = "c";
    public static String staticField;
    public String publicField;
    public final String publicFinalField = "f";
    protected String protectedField;
    String packagePrivateField;
    private String privateField;
    public transient String transientField;
    public volatile String volatileField;
}
''')

        when:
        List<Map<String, Object>> described = buildClassElement("app", '''
import { JavaFields } from "java:beside";

export class Sub extends JavaFields {
}
''', "Sub") { ClassElement element ->
            def fields = element.superType.get().getEnclosedElements(ElementQuery.ALL_FIELDS.includeHiddenElements())
            [fields.collectEntries { FieldElement field ->
                List<String> flags = []
                if (field.isFinal()) flags << "final"
                if (field.isPublic()) flags << "public"
                if (field.isProtected()) flags << "protected"
                if (field.isPackagePrivate()) flags << "package-private"
                if (field.isPrivate()) flags << "private"
                if (field.isStatic()) flags << "static"
                [field.name, flags.join(" ") + " " + field.modifiers*.name().sort()]
            }, fields.collectEntries { FieldElement field -> [field.name, field.isReflectionRequired(element)] }]
        }

        then:
        described[0] == [
            CONSTANT           : "final public static [FINAL, PUBLIC, STATIC]",
            staticField        : "public static [PUBLIC, STATIC]",
            publicField        : "public [PUBLIC]",
            publicFinalField   : "final public [FINAL, PUBLIC]",
            protectedField     : "protected [PROTECTED]",
            packagePrivateField: "package-private []",
            privateField       : "private [PRIVATE]",
            transientField     : "public [PUBLIC, TRANSIENT]",
            volatileField      : "public [PUBLIC, VOLATILE]",
        ]

        and: "only the public fields are reached without reflection from another package"
        described[1] == [
            CONSTANT           : false,
            staticField        : false,
            publicField        : false,
            publicFinalField   : false,
            protectedField     : true,
            packagePrivateField: true,
            privateField       : true,
            transientField     : false,
            volatileField      : false,
        ]
    }

    void "a class whose objects are data cannot extend a Java class"() {
        expect:
        buildErrors("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { ArrayList } from "java:java.util";

@Introspected
export class Names extends ArrayList<string> {
    own = "";
}
''').any { it.startsWith("app/source.ts:6: ") && it.contains("so the class cannot extend the Java class [java.util.ArrayList]") }
    }

    void "the public field and the private methods of a Java superclass are injected"() {
        given:
        java('''
package beside;

import io.micronaut.context.BeanContext;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;

public class InjectedBase {
    @Inject
    public BeanContext beanContext;
    public final java.util.List<String> called = new java.util.ArrayList<>();

    @Inject
    private void set(BeanContext context) {
        called.add("injected " + context.isRunning());
    }

    @PostConstruct
    private void ready() {
        called.add("ready " + beanContext.isRunning());
    }

    public boolean isRunning() {
        return beanContext.isRunning();
    }
}
''')
        def context = buildContext('''
import { InjectedBase } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class InjectedBean extends InjectedBase {
    describe(): string {
        return `running ${this.isRunning()}`;
    }
}
''')
        def bean = getBean(context, "app.InjectedBean")

        expect:
        bean.beanContext.is(context)
        bean.called == ["injected true", "ready true"]
        bean.describe() == "running true"

        cleanup:
        context?.close()
    }
}
