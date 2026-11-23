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
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

/**
 * The methods that advice implements for an abstract TypeScript class: their types and annotations, and what a visitor
 * sees of them.
 */
class IntroducedMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String STUB = '''
import { Around, InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation, provided } from "micronaut";
import type { int, JavaPublisher } from "micronaut";

export const Stub = annotation(Introduction);
export const Tx = annotation(Around);

@Singleton
@InterceptorBean(Stub)
export class StubIntroducer implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("stub " + context.getMethodName());
        const returned = context.getReturnType().getType().getName();
        return returned === "int" ? 10 : returned === "java.lang.String" ? "stubbed" : null;
    }
}

@Singleton
@InterceptorBean(Tx)
export class TxInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("tx " + context.getMethodName());
        const result = context.proceed();
        return typeof result === "string" ? `tx(${result})` : result;
    }
}
'''

    private final Recorder recorder = new Recorder()
    private Collection<TypeElementVisitor> visitors = []
    private Map<String, AnnotationMapper> mappers = [:]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source) {
        ApplicationContext context = buildContext(source)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    void "the types of the methods of a generic Java interface are those the class names"() {
        given:
        java('''
package people;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.reactivestreams.Publisher;

public interface People<T extends Person> {
    Publisher<List<T>> getPeoplePublisher();

    T getPerson();

    List<T> getPeople();

    void save(T person);

    void saveAll(List<T> person);

    T[] getPeopleArray();

    List<T[]> getPeopleListArray();

    <V extends UUID> Map<T, V> getPeopleMap();
}
''', '''
package people;

public class Person {
}
''', '''
package people;

public class SubPerson extends Person {
}
''')
        String source = STUB + '''
import { People, SubPerson } from "java:people";

export interface MyBean extends People<SubPerson> {
}

@Stub
@Singleton
@Executable
export abstract class MyBean {
}
'''
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "MyBean", source)
        Closure returned = { String name -> definition.findPossibleMethods(name).findFirst().get().returnType }

        expect:
        !definition.abstract
        definition.injectedFields.empty
        returned("getPerson").type.name == "people.SubPerson"
        returned("getPeople").type == List
        returned("getPeople").asArgument().typeVariables["E"].type.name == "people.SubPerson"
        returned("getPeopleMap").typeVariables["K"].type.name == "people.SubPerson"
        returned("getPeopleMap").typeVariables["V"].type == UUID
        returned("getPeopleArray").type.array
        returned("getPeopleArray").type.name.contains("people.SubPerson")
        returned("getPeopleListArray").typeVariables["E"].type.array
        returned("getPeoplePublisher").typeVariables["T"].typeVariables["E"].type.name == "people.SubPerson"
        definition.findPossibleMethods("save").findFirst().get().targetMethod != null
        definition.findPossibleMethods("getPerson").findFirst().get().targetMethod != null
        !definition.getTypeArguments("people.People").isEmpty()
        definition.getTypeArguments("people.People")[0].type.name == "people.SubPerson"

        when:
        ApplicationContext context = contextOf(source)
        def bean = getBean(context, "app.MyBean")

        then: "the methods are called"
        bean instanceof Intercepted
        ["getPerson", "getPeople", "getPeopleArray", "getPeoplePublisher", "getPeopleMap"].every { bean."$it"() == null }
        bean.save(null) == null
        bean.saveAll([]) == null

        cleanup:
        context?.close()
    }

    void "the types of the methods of a generic TypeScript interface are those the class names"() {
        given:
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "Store", STUB + '''
export class Person {
    name = "";
}

export class SubPerson extends Person {
    age: int = 0;
}

export interface Repository<T extends Person, ID> {
    find(id: ID): T | null;
    all(): T[];
    later(): Promise<T[]>;
    byName(): Map<string, T>;
    save(entity: T): void;
}

export interface Store extends Repository<SubPerson, string> {
}

@Stub
@Singleton
@Executable
export abstract class Store {
}
''')
        Closure returned = { String name -> definition.findPossibleMethods(name).findFirst().get().returnType }

        expect:
        definition.executableMethods*.name.sort() == ["all", "byName", "find", "later", "save"]
        returned("find").type.name == "test.SubPerson"
        definition.findMethod("find", String).present
        returned("all").type == List
        returned("all").typeVariables["E"].type.name == "test.SubPerson"
        returned("later").typeVariables["T"].typeVariables["E"].type.name == "test.SubPerson"
        returned("byName").typeVariables["V"].type.name == "test.SubPerson"
        definition.getTypeArguments("test.Repository")*.type*.name == ["test.SubPerson", "java.lang.String"]
    }

    void "a visitor annotates the methods of the interfaces of an introduction, also one that two of them declare: #what"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                if (element.owningType.packageName == "test") {
                    element.annotate("test.XMyDataMethod")
                }
            }
        }]
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "Repo3", STUB + """
export class MyBean {
    name = "";
}

export interface Repo1 {
    findAll($parameter1): $result1;
    method1($parameter1): $result1;
}

export interface Repo2<E> {
    findAll($parameter2): $result2;
    method2($parameter2): $result2;
}

export interface Repo3 extends Repo2<MyBean>, Repo1 {
}

@Stub
@Singleton
export abstract class Repo3 {
    abstract method3($parameter1): $result1;
}
""")

        expect:
        // where the parameter is the type variable alone the two are two methods to Java, of Object and of MyBean
        definition.executableMethods*.name.sort() == (what == "a parameter" ? ["findAll"] : []) + ["findAll", "method1", "method2", "method3"]
        definition.beanType.declaredMethods.findAll { it.name == "findAll" && !it.synthetic }.collectMany { it.parameterTypes.toList() }*.name as Set == declared as Set
        definition.executableMethods.every { it.hasAnnotation("test.XMyDataMethod") }

        where:
        what           | parameter1                       | result1                | parameter2                  | result2 | declared
        "publishers"   | ""                               | "JavaPublisher<MyBean>" | ""                          | "JavaPublisher<E>" | []
        "a parameter"  | "bean: MyBean"                   | "void"                 | "bean: E"                   | "void" | ["test.MyBean", "java.lang.Object"]
        "a publisher"  | "beans: JavaPublisher<MyBean>"   | "void"                 | "beans: JavaPublisher<E>"   | "void" | ["org.reactivestreams.Publisher"]
    }

    void "a visitor sees the types of a generic Java interface that an introduction implements"() {
        given:
        java('''
package generic;

import java.util.List;
import java.util.Optional;

public interface GenericRepository<ET, ID> {
    <S extends ET> S save(S entity);

    List<ET> saveAll(Iterable<ET> entities);

    Optional<ET> find(ID id);
}
''')
        Map<String, List<String>> types = [:]
        Map<String, String> typeArguments = [:]
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                if (element.declaringType.name == "generic.GenericRepository") {
                    typeArguments = element.typeArguments.collectEntries { name, type -> [name, type.name] }
                    types[element.name] = [element.genericReturnType.name] + element.genericReturnType.typeArguments.values()*.name +
                        element.parameters.collectMany { [it.genericType.name] + it.genericType.typeArguments.values()*.name }
                }
            }
        }]
        buildIntroducedBeanDefinition("test", "MyPersonRepository", STUB + '''
import { GenericRepository } from "java:generic";

export class MyPerson {
    name = "";
}

export interface MyPersonRepository extends GenericRepository<MyPerson, int> {
}

@Stub
@Singleton
export abstract class MyPersonRepository {
}
''')

        expect:
        typeArguments.ET == "test.MyPerson"
        typeArguments.ID == "java.lang.Integer"
        types.save == ["test.MyPerson", "test.MyPerson"]
        types.saveAll == ["java.util.List", "test.MyPerson", "java.lang.Iterable", "test.MyPerson"]
        types.find == ["java.util.Optional", "test.MyPerson", "java.lang.Integer"]
    }

    void "an enum as a type argument of a parameter is an enum to a visitor"() {
        given:
        boolean seen = false
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                if (element.name == "index") {
                    seen = element.parameters[0].genericType.firstTypeArgument.get().isEnum()
                    element.annotate("test.Marker")
                }
            }
        }]
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "MyBean", STUB + '''
export enum Channel {
    SYSTEM1 = "mysys",
    SYSTEM2 = "other"
}

export interface MyInterface {
    index(channels: Channel[]): void;
}

export interface MyBean extends MyInterface {
}

@Stub
@Singleton
export abstract class MyBean {
}
''')

        expect:
        seen
        definition.executableMethods.size() == 1
        definition.executableMethods[0].hasAnnotation("test.Marker")
    }

    void "a repeatable annotation of an introduced method stays repeatable when a visitor annotates the method"() {
        given:
        java('''
package repeated;

import java.lang.annotation.*;

@Repeatable(MyRepContainer.class)
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Inherited
public @interface MyRep {
    String name();

    String value();
}
''', '''
package repeated;

import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Target(ElementType.METHOD)
public @interface MyRepContainer {
    MyRep[] value();
}
''', '''
package repeated;

import java.util.Optional;

public interface CrudRepo<E, ID> {
    Optional<E> findById(ID id);

    @MyRep(name = "aa", value = "vv")
    <S extends E> S saveAndFlush(S entity);
}
''')
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                if (element.name == "saveAndFlush") {
                    element.annotate("test.MyDataMethod")
                }
            }
        }]
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "CustomCrudRepo", STUB + '''
import { CrudRepo } from "java:repeated";
import type { JavaOptional, long } from "micronaut";

export interface CustomCrudRepo extends CrudRepo<string, long> {
}

@Stub
@Singleton
export abstract class CustomCrudRepo {
    abstract findById(id: long): JavaOptional<string>;
}
''')
        Class<?> repeated = definition.class.classLoader.loadClass("repeated.MyRep")
        def method = definition.getRequiredMethod("saveAndFlush", String)

        expect:
        definition.annotationMetadata.isRepeatableAnnotation(repeated)
        method.annotationMetadata.isRepeatableAnnotation(repeated)
        method.hasAnnotation(repeated)
        method.hasAnnotation("test.MyDataMethod")
        method.getAnnotationValuesByType(repeated)*.stringValue("name")*.get() == ["aa"]
    }

    void "an introduced method has the annotations it and its parameters are written with, inherited ones are not declared"() {
        given:
        java('''
package constrained;

import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
public @interface Kept {
}
''', '''
package constrained;

import io.micronaut.context.annotation.Executable;
import jakarta.validation.constraints.*;

public interface Saving {
    @Executable
    void save(@NotBlank String name, @Min(1L) int age);

    @Kept
    @Executable
    String someMethod();

    @Kept
    @Executable
    String inheritedMethod();
}
''')
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "MyBean", STUB + '''
import { Kept, Saving } from "java:constrained";
import { Min } from "java:jakarta.validation.constraints";

export interface MyBean extends Saving {
}

@Stub
@Singleton
export abstract class MyBean {
    abstract someMethod(): string;

    @Kept
    own(@Min(2) age: int): string {
        return provided();
    }

    // @ts-expect-error a decorator on an abstract method
    @Kept
    abstract ownAbstract(): string;
}
''')
        def save = definition.findPossibleMethods("save").findFirst().get()

        expect:
        !definition.abstract
        definition.executableMethods*.name.sort() == ["inheritedMethod", "own", "ownAbstract", "save", "someMethod"]
        save.returnType.type == void
        save.arguments[0].annotationMetadata.hasAnnotation(NotBlank)
        save.arguments[1].annotationMetadata.getValue(Min, Integer).get() == 1
        definition.getRequiredMethod("someMethod").hasAnnotation("constrained.Kept")
        !definition.getRequiredMethod("someMethod").hasDeclaredAnnotation("constrained.Kept")
        definition.getRequiredMethod("own", int).hasDeclaredAnnotation("constrained.Kept")
        definition.getRequiredMethod("own", int).arguments[0].annotationMetadata.intValue(Min).asInt == 2
        definition.getRequiredMethod("ownAbstract").annotationMetadata.declaredAnnotationNames.contains("constrained.Kept")
    }

    void "of two interfaces whose methods differ in what they return, and of several layers of interfaces"() {
        given:
        java('''
package layers;

import io.micronaut.context.annotation.Executable;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Executable
public @interface MyAnn {
}
''', '''
package layers;

public interface GenericInterface {
    Number getObject();
}
''', '''
package layers;

public interface SpecificInterface {
    Integer getObject();
}
''', '''
package layers;

public interface MyInterface3 {
    @MyAnn
    String myMethod2(String param);
}
''', '''
package layers;

public interface MyInterface4 {
    String myMethod3(String param);

    String myMethod4(String param);
}
''', '''
package layers;

public interface MyInterface2 extends MyInterface3, MyInterface4 {
    @MyAnn
    String myMethod1(String param);

    @MyAnn
    @Override
    String myMethod3(String param);

    @Override
    String myMethod2(String param);

    @MyAnn
    @Override
    String myMethod4(String param);

    default String myMethod7(String param) {
        return myMethod4(param);
    }
}
''')
        ApplicationContext context = contextOf(STUB + '''
import { GenericInterface, MyAnn, MyInterface2, SpecificInterface } from "java:layers";

export interface Covariant extends GenericInterface, SpecificInterface {
    getObject(): int;
}

@Stub
@Singleton
export abstract class Covariant {
}

export interface Layers extends MyInterface2 {
}

@Stub
@Singleton
export abstract class Layers {
    // @ts-expect-error a decorator on an abstract method
    @MyAnn
    abstract myMethod5(param: string): string;

    myMethod6(param: string): string {
        return this.myMethod3(param);
    }
}
''')
        def layers = getBean(context, "app.Layers")
        BeanDefinition definition = getBeanDefinition(context, "app.Layers")

        expect:
        getBean(context, "app.Covariant").getObject() == null
        (1..7).collect { layers."myMethod$it"("abc") } == ["stubbed"] * 7
        recorded().findAll { it.startsWith("stub myMethod") }*.substring(13) == ["1", "2", "3", "4", "5", "3", "4"]
        [1, 3, 4, 5].every { definition.getRequiredMethod("myMethod$it", String).hasAnnotation("layers.MyAnn") }
        !definition.getRequiredMethod("myMethod2", String).hasAnnotation("layers.MyAnn")

        cleanup:
        context.close()
    }
}
