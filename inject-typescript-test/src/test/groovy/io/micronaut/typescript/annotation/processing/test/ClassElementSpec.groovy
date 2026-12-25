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

import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumConstantElement
import io.micronaut.inject.ast.EnumElement
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PrimitiveElement

/**
 * The members of a TypeScript class as elements: the counterpart of what the Java {@code ClassElementSpec} says of
 * queries, inheritance and modifiers. What it says of generics is in {@code GenericElementSpec}.
 */
class ClassElementSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String QUERIED = '''
import { Inject } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

export interface SomeInt {
    itfeMethod(): boolean;
    publicMethod(): boolean;
}

export interface AnotherInterface {
    publicMethod(): boolean;
    unimplementedItfeMethod(): boolean;
}

export abstract class SuperType {
    @Inject
    s1!: ConversionService;
    private s2 = true;

    private superPrivateMethod(): boolean {
        return this.s2;
    }

    publicMethod(): boolean {
        return this.superPrivateMethod();
    }

    otherSuper(): boolean {
        return true;
    }

    abstract unimplementedSuperMethod(): boolean;
}

export abstract class Test extends SuperType implements AnotherInterface, SomeInt {
    @Inject
    protected t1!: ConversionService;
    private t2 = true;

    private privateMethod(): boolean {
        return this.t2;
    }

    protected protectedMethod(): boolean {
        return this.privateMethod();
    }

    publicMethod(): boolean {
        return true;
    }

    static staticMethod(): boolean {
        return true;
    }

    abstract unimplementedItfeMethod(): boolean;

    abstract itfeMethod(): boolean;

    abstract unimplementedMethod(): boolean;
}

export class Concrete extends SuperType implements SomeInt {
    unimplementedSuperMethod(): boolean {
        return true;
    }

    itfeMethod(): boolean {
        return true;
    }
}
'''

    void "the methods of an abstract class, by what a query asks for"() {
        expect:
        buildClassElement("app", QUERIED, "Test") { ClassElement test ->
            def names = { ElementQuery query -> test.getEnclosedElements(query)*.name as Set }

            // what a class keeps to itself and its subclasses is nothing of Java
            assert names(ElementQuery.ALL_METHODS) ==
                ["publicMethod", "staticMethod", "unimplementedItfeMethod", "itfeMethod", "unimplementedMethod", "otherSuper", "unimplementedSuperMethod"] as Set
            assert names(ElementQuery.ALL_METHODS.onlyAbstract()) == ["unimplementedItfeMethod", "itfeMethod", "unimplementedMethod", "unimplementedSuperMethod"] as Set
            assert names(ElementQuery.ALL_METHODS.onlyConcrete().onlyAccessible()) == ["publicMethod", "staticMethod", "otherSuper"] as Set
            assert names(ElementQuery.ALL_METHODS.onlyStatic()) == ["staticMethod"] as Set
            assert !names(ElementQuery.ALL_METHODS.onlyInstance()).contains("staticMethod")
            assert names(ElementQuery.ALL_METHODS.onlyDeclared()) ==
                ["publicMethod", "staticMethod", "unimplementedItfeMethod", "itfeMethod", "unimplementedMethod"] as Set
            assert names(ElementQuery.ALL_METHODS.named("otherSuper")) == ["otherSuper"] as Set
            assert names(ElementQuery.ALL_METHODS.named { it.startsWith("unimplemented") }) == ["unimplementedItfeMethod", "unimplementedMethod", "unimplementedSuperMethod"] as Set
            assert names(ElementQuery.ALL_METHODS.filter { it.declaringType.simpleName == "SuperType" }) == ["otherSuper", "unimplementedSuperMethod"] as Set
            assert names(ElementQuery.ALL_METHODS.typed { it == PrimitiveElement.BOOLEAN }).size() == 7
            assert names(ElementQuery.ALL_METHODS.modifiers { it.contains(ElementModifier.STATIC) }) == ["staticMethod"] as Set
            assert test.isAbstract()
            assert test.superType.get().isAbstract()

            def publicMethods = test.getEnclosedElements(ElementQuery.ALL_METHODS.named("publicMethod"))
            assert publicMethods*.declaringType*.simpleName == ["Test"]
            assert publicMethods*.owningType*.simpleName == ["Test"]
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("otherSuper"))*.declaringType*.simpleName == ["SuperType"]
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("otherSuper"))*.owningType*.simpleName == ["Test"]

            // only a field Micronaut injects is a field of the Java type
            assert names(ElementQuery.ALL_FIELDS) == ["t1", "s1"] as Set
            assert names(ElementQuery.ALL_FIELDS.onlyDeclared()) == ["t1"] as Set
            assert names(ElementQuery.ALL_FIELD_AND_METHODS) == names(ElementQuery.ALL_METHODS) + names(ElementQuery.ALL_FIELDS)
            true
        }

        and: "a class that is not abstract has no abstract methods"
        buildClassElement("app", QUERIED, "Concrete") { ClassElement concrete ->
            assert !concrete.isAbstract()
            assert concrete.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract()).empty
            assert concrete.getEnclosedElements(ElementQuery.ALL_METHODS)*.name as Set == ["publicMethod", "otherSuper", "unimplementedSuperMethod", "itfeMethod"] as Set
            assert concrete.getEnclosedElements(ElementQuery.ALL_METHODS.named("publicMethod"))*.declaringType*.simpleName == ["SuperType"]
            true
        }
    }

    void "an array of a class is assignable as Java's arrays are"() {
        when:
        Map<String, Boolean> assignable = buildClassElement("app", '''
export class Part {
}
''', "Part") { ClassElement part ->
            ClassElement parts = part.toArray()
            [
                partFromParts       : part.isAssignable(parts),
                partsFromParts      : parts.isAssignable(parts),
                partsFromPart       : parts.isAssignable(part),
                partsToObject       : parts.isAssignable(Object.name),
                partsToCloneable    : parts.isAssignable(Cloneable.name),
                partsToSerializable : parts.isAssignable(Serializable.name),
                partsToPartName     : parts.isAssignable(part.name),
                rowsToObjects       : parts.toArray().isAssignable(ClassElement.of(Object).toArray()),
                rowsToParts         : parts.toArray().isAssignable(parts),
                partsToObjects      : parts.isAssignable(ClassElement.of(Object).toArray()),
            ]
        }

        then:
        assignable == [partFromParts: false, partsFromParts: true, partsFromPart: false, partsToObject: true, partsToCloneable: true, partsToSerializable: true,
                       partsToPartName: false, rowsToObjects: true, rowsToParts: false, partsToObjects: true]
    }

    void "the constructors of a class are its own"() {
        given:
        String source = '''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { ConversionService } from "java:io.micronaut.core.convert";
import type { int } from "micronaut";

export class Base {
    constructor(service: ConversionService) {
    }
}

export class Implicit extends Base {
}

export class Empty {
}

@Introspected
export class Data {
    constructor(a: string);
    constructor(a: string, b: int);
    constructor(readonly a: string, readonly b: int = 1, readonly c: int = 2) {
    }
}

export abstract class Abstract {
    protected constructor(readonly a: string) {
    }
}

export class Hidden {
    private constructor(readonly a: string) {
    }
}
'''
        def constructors = { String name ->
            buildClassElement("app", source, name) { ClassElement element ->
                List<ConstructorElement> own = element.getEnclosedElements(ElementQuery.CONSTRUCTORS)
                assert own*.name.every { it == "<init>" }
                assert own*.declaringType*.simpleName.every { it == name }
                assert element.accessibleConstructors.size() == own.size()
                own.collect { it.parameters*.name }
            }
        }

        expect: "a class that writes none has the one of the class it extends"
        constructors("Implicit") == [["service"]]
        constructors("Empty") == [[]]

        and: "the overload signatures of a data class are constructors of it, and the one of the body comes first"
        constructors("Data") == [["a", "b", "c"], ["a"], ["a", "b"]]
        constructors("Abstract") == [["a"]]
        buildClassElement("app", source, "Data") { it.primaryConstructor.get().parameters*.name } == ["a", "b", "c"]
        constructors("Hidden") == [["a"]]
    }

    void "a method a class inherits by several ways is one method"() {
        given:
        java('''
package inherits;

public interface Parent<I> {
    default String updateResource(String request, I parentId) {
        return "ok";
    }
}
''', '''
package inherits;

public interface Middle<I> extends Parent<I> {
    @Override
    default String updateResource(String request, I parentId) {
        return Parent.super.updateResource(request, parentId);
    }
}
''', '''
package inherits;

public interface Specific extends Parent<String> {
    String own();
}
''')

        expect:
        buildClassElement("app", '''
import type { Middle, Parent, Specific } from "java:inherits";

export class MyBean implements Middle.Required<string>, Parent.Required<string> {
    test(): void {
    }
}

export class Both implements Specific.Required, Middle.Required<string> {
    own(): string {
        return "";
    }

    updateResource(request: string, parentId: string): string {
        return request + parentId;
    }
}
''', "MyBean") { ClassElement bean ->
            assert bean.methods*.name == ["test", "updateResource"]
            assert bean.findMethod("updateResource").get().declaringType.simpleName == "Middle"
            assert bean.findMethod("updateResource").get().parameters*.genericType*.name == ["java.lang.String", "java.lang.String"]
            true
        }
    }

    void "a method knows which methods it overrides"() {
        given:
        java('''
package overridden;

import io.micronaut.context.annotation.Executable;
import java.util.List;
import java.util.Map;

public interface TestBase {
    @Executable
    void map(Map<String, List<String>> list);
}
''')

        expect:
        buildClassElement("app", '''
import type { TestBase } from "java:overridden";
import type { Map as JavaMap, List } from "java:java.util";

export interface Named {
    label(): string;
}

export class Root implements Named {
    label(): string {
        return "root";
    }

    other(): string {
        return "root";
    }

    static shared(): string {
        return "root";
    }
}

export class Middle extends Root {
    override label(): string {
        return "middle";
    }
}

export class Test extends Middle implements TestBase {
    map(list: JavaMap<string, List<string>>): void {
    }

    override label(): string {
        return "test";
    }

    static override shared(): string {
        return "test";
    }
}
''', "Test") { ClassElement test ->
            def overridden = { String name -> test.findMethod(name).get().overriddenMethods*.declaringType*.name as Set }
            assert overridden("map") == ["overridden.TestBase"] as Set
            assert overridden("label") == ["app.Middle", "app.Root", "app.Named"] as Set
            assert overridden("other") == [] as Set
            assert overridden("shared") == [] as Set
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("label"))*.declaringType*.simpleName == ["Test"]
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("label").includeOverriddenMethods())*.declaringType*.simpleName as Set ==
                ["Test", "Middle", "Root", "Named"] as Set
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("shared"))*.declaringType*.simpleName == ["Test"]
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.named("shared").includeHiddenElements())*.declaringType*.simpleName as Set == ["Test", "Root"] as Set
            true
        }
    }

    void "a field a class declares again hides the one of the class it extends"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class SuperSuperFields {
    field2 = "";
    field1 = "";
}

@Introspected
export class SuperFields extends SuperSuperFields {
    override field2 = "";
}

@Introspected
export class Fields extends SuperFields {
    field3 = "";
    private kept = "";
    protected guarded = "";
    static shared = "";
}
''', "Fields") { ClassElement element ->
            def declared = { ElementQuery query -> element.getEnclosedElements(query).groupBy { it.name }.collectEntries { [it.key, it.value*.declaringType*.simpleName as Set] } }
            assert declared(ElementQuery.ALL_FIELDS) == [field1: ["SuperSuperFields"] as Set, field2: ["SuperFields"] as Set, field3: ["Fields"] as Set]
            assert declared(ElementQuery.ALL_FIELDS.includeHiddenElements()) ==
                [field1: ["SuperSuperFields"] as Set, field2: ["SuperFields", "SuperSuperFields"] as Set, field3: ["Fields"] as Set]
            // the Java type has the fields of the properties, which are reached through its accessors
            List<FieldElement> fields = element.getEnclosedElements(ElementQuery.ALL_FIELDS)
            assert fields.every { it.isProtected() && !it.isPublic() && !it.isPrivate() && !it.isStatic() }
            assert fields.every { it.owningType.simpleName == "Fields" }
            true
        }
    }

    void "the modifiers of a member are those of the Java type"() {
        expect:
        buildClassElement("app", '''
import { Inject } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { ConversionService } from "java:io.micronaut.core.convert";

export abstract class Test {
    @Inject
    field!: ConversionService;

    method(): void {
    }

    static shared(): void {
    }

    abstract left(): void;
}

export enum Size {
    Small,
    Large
}

@Introspected
export class Data {
    size = Size.Small;
}
''', "Test") { ClassElement test ->
            assert test.findField("field").get().modifiers == [ElementModifier.PUBLIC] as Set
            assert test.findMethod("method").get().modifiers == [ElementModifier.PUBLIC] as Set
            assert test.findMethod("shared").get().modifiers == [ElementModifier.PUBLIC, ElementModifier.STATIC] as Set
            assert test.findMethod("left").get().modifiers == [ElementModifier.PUBLIC, ElementModifier.ABSTRACT] as Set
            assert test.modifiers == [ElementModifier.PUBLIC, ElementModifier.ABSTRACT] as Set
            assert test.isPublic() && !test.isPrivate() && !test.isFinal() && !test.isPackagePrivate()
            true
        }
    }

    void "the constants of an enum are fields for a query that asks for them"() {
        expect:
        buildClassElement("app", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { HttpMethod } from "java:io.micronaut.http";

export enum Size {
    Small = "small",
    ExtraLarge = "xl"
}

export type Mode = "fast" | "slow";

@Controller("/test")
export class TestController {
    @Get("/size")
    size(size: Size): Size {
        return size;
    }

    @Get("/mode")
    mode(): Mode {
        return "fast";
    }

    @Get("/method")
    method(method: HttpMethod): HttpMethod {
        return method;
    }
}
''', "TestController") { ClassElement controller ->
            ClassElement size = controller.findMethod("size").get().returnType
            assert size instanceof EnumElement
            assert size.isEnum()
            assert size.values() == ["SMALL", "EXTRA_LARGE"]
            assert size.elements()*.name == ["SMALL", "EXTRA_LARGE"]
            assert controller.findMethod("size").get().parameters[0].type instanceof EnumElement
            assert size.getEnclosedElements(ElementQuery.ALL_FIELDS).empty
            List<FieldElement> constants = size.getEnclosedElements(ElementQuery.ALL_FIELDS.includeEnumConstants())
            assert constants*.name == ["SMALL", "EXTRA_LARGE"]
            assert constants.every { it instanceof EnumConstantElement && it.isStatic() && it.isFinal() && it.declaringType.name == "app.Size" }
            assert size.getEnclosedElements(ElementQuery.ALL_FIELDS.includeEnumConstants().named("SMALL"))*.name == ["SMALL"]
            assert size.getEnclosedElements(ElementQuery.ALL_FIELD_AND_METHODS.includeEnumConstants()).findAll { it instanceof EnumConstantElement }.size() == 2
            assert size.getEnclosedElements(ElementQuery.of(EnumConstantElement))*.name == ["SMALL", "EXTRA_LARGE"]
            // a union of string literals is an enum to Java too, and an enum of Java is one of Java
            assert controller.findMethod("mode").get().returnType.values() == ["FAST", "SLOW"]
            assert controller.findMethod("method").get().returnType.values().contains("POST")
            true
        }
    }

    void "what a visitor is handed of a controller that extends other classes"() {
        expect:
        buildClassElement("app", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

export class Base {
    hellohello(name: string): string {
        return name;
    }
}

export class BaseTestController extends Base {
    hello(name: string): string {
        return name;
    }

    @Get("/base")
    base(name: string): string {
        return name;
    }

    baseOverrideAnnotInBase(name: string): string {
        return name;
    }

    @Get("/noannotinbase")
    baseOverrideNoAnnotInBase(name: string): string {
        return name;
    }
}

@Controller("/test")
export class TestController extends BaseTestController {
    @Get("/getMethod")
    getMethod(argument: int[]): string {
        return "";
    }

    @Get("/hello/annotinbase")
    override baseOverrideAnnotInBase(name: string): string {
        return name;
    }

    @Get("/noannotinbase")
    override baseOverrideNoAnnotInBase(name: string): string {
        return name;
    }

    @Get("/hellohello")
    override hellohello(name: string): string {
        return name;
    }
}
''', "TestController") { ClassElement controller ->
            List<MethodElement> methods = controller.getEnclosedElements(ElementQuery.ALL_METHODS)
            assert methods.size() == 6
            assert methods.findAll { it.hasAnnotation("io.micronaut.http.annotation.Get") }.size() == 5
            assert methods.every { it.owningType.name == "app.TestController" }
            assert methods.findAll { it.declaringType.name == "app.TestController" }*.name as Set ==
                ["getMethod", "baseOverrideAnnotInBase", "baseOverrideNoAnnotInBase", "hellohello"] as Set
            true
        }
    }

    void "a class is equal to itself and to no primitive"() {
        expect:
        buildClassElement("app", '''
import type { int, long } from "micronaut";

export class Test {
    test1(): boolean {
        return true;
    }

    nothing(): void {
    }

    count(total: long): int {
        return 1;
    }

    self(): Test {
        return this;
    }
}
''', "Test") { ClassElement test ->
            assert test != PrimitiveElement.BOOLEAN
            assert test != PrimitiveElement.BOOLEAN.withArrayDimensions(4)
            assert PrimitiveElement.VOID != test
            assert PrimitiveElement.INT.withArrayDimensions(2) != test
            assert test.findMethod("test1").get().returnType == PrimitiveElement.BOOLEAN
            assert PrimitiveElement.BOOLEAN == test.findMethod("test1").get().returnType
            assert test.findMethod("count").get().returnType.name == "int"
            assert test.findMethod("count").get().parameters[0].type.name == "long"
            assert test.findMethod("self").get().returnType == test
            assert test.findMethod("self").get().returnType.hashCode() == test.hashCode()
            // a primitive is never null, and void is neither
            assert test.findMethod("test1").get().returnType.isNonNull()
            assert !test.findMethod("test1").get().returnType.isNullable()
            assert !test.findMethod("nothing").get().returnType.isNonNull()
            assert !test.findMethod("nothing").get().returnType.isNullable()
            true
        }
    }

    void "a class has the name and the package of its source"() {
        expect:
        buildClassElement("abc.my.pkgeltest", "export class PckElementTest {}", "PckElementTest") { ClassElement element ->
            assert element.name == "abc.my.pkgeltest.PckElementTest"
            assert element.simpleName == "PckElementTest"
            assert element.canonicalName == "abc.my.pkgeltest.PckElementTest"
            assert element.packageName == "abc.my.pkgeltest"
            assert element.package.name == "abc.my.pkgeltest"
            assert element.package.simpleName == "pkgeltest"
            assert !element.isInner()
            assert element.enclosingType.isEmpty()
            assert element.getEnclosedElements(ElementQuery.ALL_INNER_CLASSES).empty
            true
        }
    }

    void "an annotation a visitor adds goes through the transformers"() {
        expect:
        buildClassElement("app", "export class Test {}", "Test") { ClassElement element ->
            assert !element.hasAnnotation(AnnotationUtil.SINGLETON)
            element.annotate("javax.inject.Singleton")
            assert !element.hasAnnotation("javax.inject.Singleton")
            assert element.hasAnnotation(AnnotationUtil.SINGLETON)
            true
        }
    }

    void "a parameter has the annotations of the parameter of the Java method it implements, and the first of two interfaces counts"() {
        given:
        java('''
package conflicts;

import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.PARAMETER})
public @interface First {
}
''', '''
package conflicts;

import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.PARAMETER})
public @interface Second {
}
''', '''
package conflicts;

public interface BaseRepository<K, V> {
    @First
    V findById(@First K key);
}
''', '''
package conflicts;

public interface Finder<K, V> {
    @Second
    V findById(@Second K key);
}
''')

        expect:
        buildClassElement("app", '''
import type { BaseRepository, Finder } from "java:conflicts";
import type { long } from "micronaut";

export class MyBean {
}

export interface Open extends BaseRepository<long, MyBean>, Finder<long, MyBean> {
}

export abstract class Left implements BaseRepository<long, MyBean> {
    abstract findById(key: long): MyBean;
}

export class Written implements BaseRepository<long, MyBean> {
    findById(key: long): MyBean {
        return new MyBean();
    }
}
''', name) { ClassElement element ->
            MethodElement method = element.findMethod("findById").get()
            assert method.genericReturnType.name == "app.MyBean"
            assert method.parameters[0].genericType.name == "java.lang.Long"
            assert method.annotationNames.contains("conflicts.First")
            assert !method.annotationNames.contains("conflicts.Second")
            assert method.parameters[0].annotationNames.contains("conflicts.First")
            assert !method.parameters[0].annotationNames.contains("conflicts.Second")
            assert element.getEnclosedElements(ElementQuery.ALL_METHODS.named("findById")).size() == 1
            true
        }

        where:
        name << ["Open", "Left", "Written"]
    }

    void "the properties of a Java type a method names are those Java gives it"() {
        expect:
        buildClassElement("app", '''
import type { Pageable } from "java:pages";

export class Test {
    page(): Pageable {
        throw new Error();
    }
}
''', "Test") { ClassElement test ->
            def properties = test.findMethod("page").get().returnType.beanProperties
            assert properties*.name as Set == ["number", "orders", "sorted"] as Set
            def order = properties.find { it.name == "orders" }.genericType.firstTypeArgument.get()
            assert order.beanProperties*.name as Set == ["direction", "property"] as Set
            assert order.beanProperties.find { it.name == "direction" }.type.isEnum()
            assert order.beanProperties.find { it.name == "direction" }.type instanceof EnumElement
            true
        }
    }

    void "the annotations of a data class are part of the type wherever a member names it"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    title = "";
}

export interface Operations<T extends Book> {
    save(name: string): T;
}

export class MyBean {
    saveAll(books: Book[]): void {
    }

    saveAll2<T extends Book>(books: T[]): void {
    }

    save<T extends Book>(book: T): void {
    }

    get(): Book {
        return new Book();
    }

    operations<T extends Book>(operations: Operations<T>): void {
    }
}
''', "MyBean") { ClassElement bean ->
            assert bean.findMethod("saveAll").get().parameters[0].type.getTypeArguments(List).get("E").hasAnnotation(Introspected)
            assert bean.findMethod("saveAll2").get().parameters[0].type.getTypeArguments(List).get("E").hasAnnotation(Introspected)
            assert bean.findMethod("save").get().parameters[0].type.hasAnnotation(Introspected)
            assert bean.findMethod("get").get().returnType.hasAnnotation(Introspected)
            assert bean.findMethod("get").get().genericReturnType.hasAnnotation(Introspected)
            def operations = bean.findMethod("operations").get().parameters[0].type
            assert operations.findMethod("save").get().returnType.hasAnnotation(Introspected)
            assert operations.findMethod("save").get().genericReturnType.hasAnnotation(Introspected)
            true
        }
    }

    def setup() {
        if (specificationContext.currentFeature.name.startsWith("the properties of a Java type")) {
            java('''
package pages;

import java.util.List;

public interface Pageable {
    int getNumber();

    List<Order> getOrders();

    default boolean isSorted() {
        return false;
    }

    class Order {
        public Direction getDirection() {
            return Direction.UP;
        }

        public String getProperty() {
            return "";
        }
    }

    enum Direction {
        UP, DOWN
    }
}
''')
        }
    }
}
