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
import io.micronaut.aop.exceptions.UnimplementedAdviceException
import io.micronaut.context.ApplicationContext
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.context.event.StartupEvent
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.AdvisedBeanType
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * Advice that implements the methods of an abstract TypeScript class: the methods it implements, the methods that
 * are left alone, and the interfaces advice adds.
 */
class IntroductionAdviceSpec extends AbstractTypeScriptTypeElementSpec {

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

    void "a method with a body and a Java default method are left alone, also where an interface has the advice"() {
        given:
        java('''
package adviced;

import io.micronaut.typescript.annotation.processing.test.fixture.Stub;

public interface Bar {
    @Stub
    String nonAbstract();

    String another();

    String overridden();
}
''', '''
package adviced;

import io.micronaut.typescript.annotation.processing.test.fixture.Stub;

@Stub
public interface Foo extends Bar {
    default String anotherNonAbstract() {
        return "good";
    }

    @Override
    default String overridden() {
        return "good";
    }
}
''')
        ApplicationContext context = contextOf(STUB + '''
import { Foo } from "java:adviced";

export abstract class Parent {
    parentName(): string {
        return "parent";
    }

    abstract description(): string;
}

export interface Described {
    description(): string;
}

export interface MyBean extends Foo {
}

@Stub
@Singleton
export abstract class MyBean extends Parent implements Described {
    abstract isAbstract(): string | null;

    abstract count(): int;

    nonAbstract(): string {
        return "good";
    }

    another(): string {
        return "good";
    }

    description(): string {
        return "description";
    }

    calling(): string {
        return this.another() + " " + this.parentName() + " " + this.count();
    }
}
''')
        context.registerSingleton(new io.micronaut.typescript.annotation.processing.test.fixture.StubInterceptor())
        def bean = getBean(context, "app.MyBean")

        expect:
        bean instanceof Intercepted
        bean.nonAbstract() == "good"
        bean.another() == "good"
        bean.anotherNonAbstract() == "good"
        bean.overridden() == "good"
        bean.description() == "description"
        bean.parentName() == "parent"
        recorded() == []

        and:
        bean.isAbstract() == "stubbed"
        bean.count() == 10
        recorded() == ["stub isAbstract", "stub count"]

        and: "a method with a body calls the implemented one"
        bean.calling() == "good parent 10"

        cleanup:
        context.close()
    }

    void "the nested types in the signatures of a Java class that is extended are named as Java names them"() {
        given:
        java('''
package repositories;

import java.util.Map;

public interface Remote {
    interface ToIntFunction<T> extends java.util.function.ToIntFunction<T> {
    }

    interface Function<T, R> extends java.util.function.Function<T, R> {
    }
}
''', '''
package repositories;

import java.util.List;

public abstract class AbstractBase<ID, T> {
    public int sum(Remote.ToIntFunction<? super T> extractor) {
        return all().stream().mapToInt(extractor).sum();
    }

    public <R> List<R> map(Remote.Function<? super T, ? extends R> mapper, Listener<? super T> listener) {
        all().forEach(listener::heard);
        return all().stream().<R>map(mapper).toList();
    }

    public void addListener(Listener<? super T> listener) {
        all().forEach(listener::heard);
    }

    protected abstract List<? extends T> all();

    public interface Listener<E> {
        void heard(E entity);
    }
}
''', '''
package repositories;

public abstract class AbstractNamed<T, ID> extends AbstractBase<ID, T> {
    public abstract int count();
}
''')
        ApplicationContext context = contextOf(STUB + '''
import { List } from "java:java.util";
import { AbstractBase, AbstractNamed, Remote } from "java:repositories";
import type { JavaList } from "micronaut";

export class Book {
    constructor(private readonly name: string) {
    }

    title(): string {
        return this.name;
    }
}

@Stub
@Singleton
export abstract class BookRepository extends AbstractNamed<Book, string> {
    protected override all(): JavaList<Book> {
        return List.of(new Book("one"), new Book("three"));
    }
}

@Singleton
export class Loud extends AbstractNamed<Book, string> {
    protected override all(): JavaList<Book> {
        return List.of(new Book("two"));
    }

    override count(): int {
        return 1;
    }

    override sum(extractor: Remote.ToIntFunction<Book>): int {
        return super.sum(extractor) * 2;
    }

    override addListener(listener: AbstractBase.Listener<Book>): void {
        super.addListener(listener);
    }
}
''')
        context.registerSingleton(new io.micronaut.typescript.annotation.processing.test.fixture.StubInterceptor())
        def loader = context.classLoader
        def heard = []
        def length = { it.title().length() }.asType(loader.loadClass('repositories.Remote$ToIntFunction'))
        def title = { it.title() }.asType(loader.loadClass('repositories.Remote$Function'))
        def listener = { heard << it.title() }.asType(loader.loadClass('repositories.AbstractBase$Listener'))
        def books = getBean(context, "app.BookRepository")
        def loud = getBean(context, "app.Loud")

        expect:
        books.count() == 10
        books.sum(length) == 8
        books.map(title, listener) == ["one", "three"]
        loud.sum(length) == 6

        when:
        loud.addListener(listener)

        then:
        heard == ["one", "three", "two"]

        cleanup:
        context.close()
    }

    void "fields and methods of an introduction are injected, and an executable method is called without reflection"() {
        given:
        String source = STUB + '''
import { Value } from "java:io.micronaut.context.annotation";

@Singleton
export class SomeOther {
    name(): string {
        return "other";
    }
}

@Stub
@Singleton
export abstract class AbstractBean {
    @Value("something")
    protected foo!: string;

    @Inject
    protected someOther!: SomeOther;

    private seen = "";

    @Inject
    setFoo(foo: SomeOther): void {
        this.seen += foo.name();
    }

    @Inject
    setValue(@Value("value") value: string): void {
        this.seen += value;
    }

    abstract isAbstract(): string;

    @Executable
    nonAbstract(): string {
        return `good ${this.foo} ${this.someOther.name()} ${this.isAbstract()} ` + (this.seen.includes("other") && this.seen.includes("value"));
    }
}
'''
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "AbstractBean", source)

        expect:
        !definition.abstract
        definition.injectedMethods*.name.findAll { it in ["setFoo", "setValue"] }.sort() == ["setFoo", "setValue"]
        definition.findMethod("nonAbstract").present
        !definition.findMethod("nonAbstract").get().getClass().name.contains("ReflectionExecutableMethod")

        when:
        ApplicationContext context = contextOf(source)

        then:
        getBean(context, "app.AbstractBean").nonAbstract() == "good something other stubbed true"

        cleanup:
        context?.close()
    }

    void "a method that no advice implements fails, and the others are called"() {
        given:
        java('''
package notimplemented;

import io.micronaut.aop.*;
import io.micronaut.context.annotation.Type;
import java.lang.annotation.*;

@Introduction
@Type(NotImplementedAdvice.class)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface NotImplemented {
}
''', '''
package notimplemented;

import io.micronaut.aop.*;
import jakarta.inject.Singleton;

@Singleton
public class NotImplementedAdvice implements MethodInterceptor<Object, Object> {
    public boolean invoked;

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        invoked = true;
        return context.proceed();
    }
}
''')
        String source = STUB + '''
import { NotImplemented } from "java:notimplemented";

@NotImplemented
@Singleton
export abstract class MyBean {
    abstract test(): void;

    test2(): string {
        return "good";
    }

    @Tx
    test3(arg: string): string {
        return arg;
    }

    test4(): string {
        this.test();
        return "never";
    }
}
'''
        BeanDefinition definition = buildIntroducedBeanDefinition("test", "MyBean", source)
        ApplicationContext context = contextOf(source)
        def bean = getBean(context, "app.MyBean")
        def advice = context.getBean(context.classLoader.loadClass("notimplemented.NotImplementedAdvice"))

        expect:
        definition instanceof AdvisedBeanType
        definition.interceptedType.name == "test.MyBean"

        when:
        bean.test()

        then:
        thrown(UnimplementedAdviceException)
        advice.invoked

        when: "TypeScript calls it"
        bean.test4()

        then:
        thrown(UnimplementedAdviceException)

        when:
        advice.invoked = false

        then:
        bean.test2() == "good"
        bean.test3("arg") == "tx(arg)"
        !advice.invoked

        cleanup:
        context?.close()
    }

    void "an expression in the annotation of an introduction is evaluated, also in an annotation it nests"() {
        given:
        ApplicationContext context = contextOf('''
import { InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";

export const Expr = annotation<{ value: string }>();
export const Nested = annotation<{ value: (typeof Expr)[] }>(Introduction);
export const Plain = annotation<{ value: string }>(Introduction);

@Singleton
@InterceptorBean(Plain)
export class PlainIntroduction implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.stringValue(Plain).orElse("not set");
    }
}

@Singleton
@InterceptorBean(Nested)
export class NestedIntroduction implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.getAnnotation(Nested)!.getAnnotations("value").get(0).stringValue().orElse("not set");
    }
}

@Singleton
@Plain("#{'foo'}")
export abstract class MyPlain {
    abstract test(): string;

    @Plain("#{'bar'}")
    test2(): string {
        return provided();
    }
}

@Singleton
@Nested([Expr("#{'foo'}")])
export abstract class MyNested {
    abstract test(): string;

    @Nested([Expr("#{'bar'}")])
    test2(): string {
        return provided();
    }
}
''')

        expect:
        getBean(context, "app.MyPlain").test() == "foo"
        getBean(context, "app.MyPlain").test2() == "bar"
        getBean(context, "app.MyNested").test() == "foo"
        getBean(context, "app.MyNested").test2() == "bar"

        cleanup:
        context.close()
    }

    void "which methods of an introduction are intercepted"() {
        given:
        java('''
package defaulted;

public interface Defaulted {
    String abstractMethod();

    default String defaultMethod() {
        return "default";
    }
}
''')
        Closure<List<String>> methods = { String decorators, String body ->
            buildIntroducedBeanDefinition("test", "MyBean", STUB + """
import { Defaulted } from "java:defaulted";

export interface MyBean extends Defaulted {
}

@Stub
$decorators
@Singleton
export abstract class MyBean {
    $body
}
""").executableMethods*.name.toSorted()
        }

        expect: "those without a body where there is no advice around the class"
        methods("", "concrete(): string { return 'concrete'; }") == ["abstractMethod"]

        and: "one with advice of its own"
        methods("", "@Tx advised(): string { return 'advised'; } concrete(): string { return 'concrete'; }") == ["abstractMethod", "advised"]

        and: "and the others of a class with advice, not the private ones"
        methods("@Tx", "concrete(): string { return this.hidden() + this.#hard(); } private hidden(): string { return 'private'; } " +
            "#hard(): string { return 'hard'; }") == ["abstractMethod", "concrete", "defaultMethod"]
    }

    @PendingFeature(reason = "AopIntroductionProxySupportedBeanElementCreator intercepts every method of an abstract class with advice around it, for Java too")
    void "a static method of an introduction with advice around the class is not intercepted"() {
        expect:
        buildIntroducedBeanDefinition("test", "MyBean", STUB + '''
@Stub
@Tx
@Singleton
export abstract class MyBean {
    abstract one(): string;

    static fixed(): string {
        return "static";
    }
}
''').executableMethods*.name == ["one"]
    }

    void "advice around a class whose other methods are introduced, one of them of a generic Java interface"() {
        given:
        java('''
package repo;

public interface DeleteByIdCrudRepo<ID> {
    void deleteById(ID id);

    String findById(ID id);
}
''')
        ApplicationContext context = contextOf(STUB + '''
import { DeleteByIdCrudRepo } from "java:repo";

@Tx
@Stub
@Singleton
export abstract class MyAbstractRepo implements DeleteByIdCrudRepo<int> {
    findById(id: int): string {
        return "ABC" + id;
    }

    abstract deleteById(id: int): void;

    abstract describe(): string;

    twice(id: int): string {
        return this.findById(id) + " " + this.describe();
    }
}
''')
        BeanDefinition definition = getBeanDefinition(context, "app.MyAbstractRepo")
        def repo = getBean(context, "app.MyAbstractRepo")

        expect:
        definition.getRequiredMethod("findById", Integer)
        definition.getRequiredMethod("findById", Integer).invoke(repo, 5) == "tx(ABC5)"
        repo.findById(5) == "tx(ABC5)"

        when:
        repo.deleteById(5)

        then:
        recorded()[-2..-1] == ["tx deleteById", "stub deleteById"]
        repo.describe() == "tx(stubbed)"

        and: "a call the class makes to itself is advised too"
        repo.twice(5) == "tx(tx(ABC5) tx(stubbed))"

        cleanup:
        context.close()
    }

    void "advice implements an interface for a class: #what"() {
        given:
        if (mapped) {
            mappers["app.Listening"] = new NamedAnnotationMapper() {
                @Override
                String getName() {
                    return "app.Listening"
                }

                @Override
                List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                    return [AnnotationValue.builder("app.ListenerAdvice").build()]
                }
            }
        }
        ApplicationContext context = contextOf(STUB + """
import { ApplicationEventListener } from "java:io.micronaut.context.event";

export const ListenerAdvice = annotation(Introduction({ interfaces: ApplicationEventListener }), Executable);
export const Listening = annotation();

@Singleton
@InterceptorBean(ListenerAdvice)
export class ListenerAdviceInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        if (context.getMethodName() === "onApplicationEvent") {
            this.recorder.record("received");
            return null;
        }
        return context.proceed();
    }

    getOrder(): int {
        return -10;
    }
}

@${mapped ? 'Listening' : 'ListenerAdvice'}
@Stub
@Singleton
export $kind class MyBean {
    ${kind == 'abstract' ? 'abstract getBar(): string;' : ''}

    @Executable
    getFoo(): string {
        return "good";
    }
}
""")
        BeanDefinition definition = getBeanDefinition(context, "app.MyBean")
        def bean = getBean(context, "app.MyBean")

        expect:
        !definition.abstract
        ApplicationEventListener.isAssignableFrom(definition.beanType)
        definition.findMethod("getFoo").present
        definition.findMethod("onApplicationEvent", Object).present
        bean.getFoo() == "good"
        kind != "abstract" || bean.getBar() == "stubbed"

        when:
        recorder.recorded()
        bean.onApplicationEvent(new StartupEvent(context))

        then:
        recorded().contains("received")

        cleanup:
        context.close()

        where:
        what                            | kind       | mapped
        "a concrete one"                | ""         | false
        "an abstract one"               | "abstract" | false
        "by an annotation mapper alone" | ""         | true
    }

    void "one annotation that implements an interface and is advice around the class"() {
        given:
        java('''
package custom;

public interface CustomProxy {
    boolean isProxy();
}
''')
        ApplicationContext context = contextOf(STUB + '''
import { OneObject } from "java:io.micronaut.context.typescript";
import { CustomProxy } from "java:custom";

export const ProxyAdvice = annotation(Around, Introduction({ interfaces: CustomProxy }));
export const ProxyIntroduction = annotation(Introduction({ interfaces: CustomProxy }));
export const ProxyAround = annotation(Around);

abstract class AnsweringInterceptor {
    intercept(context: MethodInvocationContext<any, any>): any {
        switch (context.getMethodName()) {
            case "isProxy":
                return true;
            case "getId":
                return 1;
            default:
                return context.proceed();
        }
    }
}

@Singleton
@InterceptorBean(ProxyAdvice)
export class ProxyAdviceInterceptor extends AnsweringInterceptor implements MethodInterceptor.Required<any, any> {
}

@Singleton
@InterceptorBean(ProxyIntroduction)
export class ProxyIntroductionInterceptor extends AnsweringInterceptor implements MethodInterceptor.Required<any, any> {
}

@Singleton
@InterceptorBean(ProxyAround)
export class ProxyAroundInterceptor extends AnsweringInterceptor implements MethodInterceptor.Required<any, any> {
}

@Singleton
@OneObject
@ProxyAdvice
export class One {
    private names: string[][] = [["a"]];

    getId(): int {
        return 2;
    }

    getName(): string | null {
        return null;
    }

    setNames(names: string[][]): void {
        this.names = names;
    }

    getNames(): string[][] {
        return this.names;
    }
}

@Singleton
@ProxyIntroduction
@ProxyAround
export class Two {
    getId(): int {
        return 2;
    }
}

@Singleton
@Executable
@ProxyIntroduction
export class Three {
    getId(): int {
        return 2;
    }
}

@Singleton
@ProxyAdvice
export class Empty {
}
''')
        def one = getBean(context, "app.One")
        BeanDefinition definition = getBeanDefinition(context, "app.One")

        expect:
        one.isProxy()
        one.getId() == 1
        one.getName() == null
        definition.executableMethods*.name.sort() == ["getId", "getName", "getNames", "isProxy", "setNames"]
        getBean(context, "app.Two").isProxy()
        getBean(context, "app.Two").getId() == 1
        getBeanDefinition(context, "app.Two").executableMethods*.name.sort() == ["getId", "isProxy"]

        and: "a list of lists, which is what an array of arrays is in TypeScript"
        definition.findMethod("getNames").get().returnType.asArgument().firstTypeVariable.get().type == List
        definition.findMethod("setNames", List).get().invoke(one, [["b"], ["c"]]) == null
        one.getNames() == [["b"], ["c"]]

        and: "an introduction alone has the introduced methods and the executable ones, which run as they are"
        getBean(context, "app.Three").isProxy()
        getBean(context, "app.Three").getId() == 2
        getBeanDefinition(context, "app.Three").executableMethods*.name.sort() == ["getId", "isProxy"]

        and:
        getBean(context, "app.Empty").isProxy()

        cleanup:
        context.close()
    }
}
