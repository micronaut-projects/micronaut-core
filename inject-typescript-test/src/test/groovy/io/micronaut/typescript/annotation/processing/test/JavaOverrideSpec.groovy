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
import io.micronaut.core.type.Argument
import io.micronaut.core.type.WildcardArgument
import spock.lang.PendingFeature

import java.util.concurrent.TimeoutException
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier

/**
 * Methods of TypeScript classes that implement and override the methods of Java types: generic signatures, default methods,
 * overloads, varargs and checked exceptions.
 */
class JavaOverrideSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String BOOK = '''
package overrides;

public class Book {
}
'''

    void "a method with the types of the class, and one with a type variable, implement a method that declares one"() {
        given:
        java(BOOK, '''
package overrides;

import java.util.List;

public interface GenericSaveRepository<E> {
    <S extends E> List<S> saveAll(Iterable<S> entities);

    <S extends E> S save(S entity);
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { Book, GenericSaveRepository } from "java:overrides";
import type { JavaIterable } from "micronaut";

@Singleton
export class Typed implements GenericSaveRepository.Required<Book> {
    saveAll<S extends Book>(entities: JavaIterable<S>): S[] {
        return [...entities];
    }

    save<S extends Book>(entity: S): S {
        return entity;
    }
}
''')
        def repository = getBean(context, "app.Typed")
        def book = context.classLoader.loadClass("overrides.Book").newInstance()
        def saveAll = repository.class.declaredMethods.find { it.name == "saveAll" && !it.bridge }

        expect:
        saveAll.parameterTypes == [Iterable] as Class[]
        saveAll.typeParameters*.name == ["S"]
        saveAll.typeParameters[0].bounds*.typeName == ["overrides.Book"]
        saveAll.genericReturnType.toString() == "java.util.List<S>"
        repository.saveAll([book]) == [book]
        repository.save(book).is(book)

        cleanup:
        context.close()
    }

    void "a method of Java with a type variable bounded by a class of TypeScript is implemented with it"() {
        given:
        java('''
package overrides;

import java.util.List;

public interface EntityRepository<E> {
    <S extends E> S save(S entity);

    <S extends E> S update(S entity);

    <S extends E> List<S> saveAll(Iterable<S> entities);
}
''')
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { EntityRepository } from "java:overrides";
import type { JavaIterable } from "micronaut";

@Introspected
export class Account {
    constructor(readonly name: string) {
    }
}

export abstract class Entities<T> implements EntityRepository.Required<T> {
    save<S extends T>(entity: S): S {
        return entity;
    }

    update(entity: T): any {
        return entity;
    }

    saveAll<S extends T>(entities: JavaIterable<S>): S[] {
        return [...entities];
    }
}

@Singleton
export class Accounts implements EntityRepository.Required<Account> {
    save<S extends Account>(entity: S): S {
        return entity;
    }

    // with the types of the class, and no variable of its own
    update(entity: Account): any {
        return entity;
    }

    saveAll<S extends Account>(entities: JavaIterable<S>): S[] {
        return [...entities];
    }
}

@Singleton
export class OtherAccounts extends Entities<Account> {
}
''')
        Class<?> account = context.classLoader.loadClass("app.Account")
        def ada = account.newInstance("Ada")

        expect: "the Java types declare the type variable, bounded as the class says"
        for (name in ["Accounts", "Entities"]) {
            Class<?> type = context.classLoader.loadClass("app.$name")
            for (method in type.declaredMethods.findAll { it.name in ["save", "update", "saveAll"] && !it.bridge }) {
                assert method.typeParameters*.name == ["S"]
                assert method.typeParameters[0].bounds*.typeName == [name == "Accounts" ? "app.Account" : "T"]
                assert method.genericParameterTypes*.typeName == [method.name == "saveAll" ? "java.lang.Iterable<S>" : "S"]
                assert method.genericReturnType.typeName == (method.name == "saveAll" ? "java.util.List<S>" : "S")
            }
        }

        and:
        for (name in ["Accounts", "OtherAccounts"]) {
            def repository = getBean(context, "app.$name")
            assert repository.save(ada).name == "Ada"
            assert repository.update(ada).name == "Ada"
            assert repository.saveAll([ada])*.name == ["Ada"]
        }

        cleanup:
        context?.close()
    }

    void "a wildcard of a signature that is implemented is on the argument, and one of a type argument of the interface"() {
        given:
        java(BOOK, '''
package overrides;

import io.micronaut.context.annotation.Executable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

public interface WildcardContract<T> {
    @Executable
    void accept(List<? extends Number> numbers);

    @Executable
    void consume(Consumer<? super T> consumer);

    @Executable
    void any(Optional<?> value);

    @Executable
    void chars(List<? extends char[]> chars);
}
''', '''
package overrides;

import java.util.List;
import java.util.function.Supplier;

public interface WildcardSupplier extends Supplier<List<? extends Number>> {
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { Consumer } from "java:java.util.function";
import type { Book, WildcardContract, WildcardSupplier } from "java:overrides";
import type { JavaList, JavaOptional } from "micronaut";

@Singleton
export class Contract implements WildcardContract<Book> {
    accept(numbers: JavaList<any>): void {
    }

    consume(consumer: any): void {
    }

    any(value: JavaOptional<any>): void {
    }

    chars(chars: JavaList<any>): void {
    }
}

@Singleton
export class Supplied implements WildcardSupplier {
    get(): JavaList<any> {
        return null!;
    }
}
''')
        def definition = getBeanDefinition(context, "app.Contract")
        def argument = { String name, Class type -> definition.findMethod(name, type).get().arguments[0] }
        def wildcard = { Argument<?> of -> (WildcardArgument<?>) of.typeParameters[0] }
        def supplied = getBeanDefinition(context, "app.Supplied").getTypeArguments(Supplier)[0]

        expect:
        wildcard(argument("accept", List)).upperBounds*.type == [Number]
        wildcard(argument("accept", List)).lowerBounds.empty
        wildcard(argument("consume", Consumer)).type.name == "overrides.Book"
        wildcard(argument("consume", Consumer)).lowerBounds*.type*.name == ["overrides.Book"]
        wildcard(argument("any", Optional)).upperBounds*.type == [Object]
        wildcard(argument("chars", List)).type == char[]
        !(argument("accept", List) instanceof WildcardArgument)
        supplied.type == List
        supplied.typeParameters[0].type == Number
        ((WildcardArgument) supplied.typeParameters[0]).upperBounds*.type == [Number]

        cleanup:
        context.close()
    }

    void "a wildcard bounded by the type variable of the interface, which stands for a TypeScript class"() {
        given:
        java('''
package overrides;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

public interface Converter<T> {
    String write(List<? extends T> type, T value);

    T read(List<? super T> type, String text);

    <R> List<R> map(Function<? super T, ? extends R> function, Map<String, ? extends List<? extends T>[]> values, int... counts);

    int count(List<T>[] lists, Map<String, ? extends List<? super T>> values);

    static <T> String writeWith(Converter<T> converter, T value) {
        return converter.write(List.of(value), value);
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Converter } from "java:overrides";
import type { JavaList } from "micronaut";

@Introspected
export class Point {
    x: number;

    constructor(x: number) {
        this.x = x;
    }
}

@Singleton
export class PointConverter implements Converter<Point> {
    write(type: JavaList<Point>, value: Point): string {
        return "x=" + value.x;
    }

    read(type: JavaList<Point>, text: string): Point {
        return new Point(Number(text.substring(2)));
    }

    map(convert: any, values: any, counts: any): any {
        return null;
    }

    count(lists: any, values: any): number {
        return 0;
    }
}

export abstract class Converting<V> implements Converter<V> {
    abstract write(type: JavaList<V>, value: V): string;

    abstract read(type: JavaList<V>, text: string): V;

    abstract map(convert: any, values: any, counts: any): any;

    abstract count(lists: any, values: any): number;
}
''')
        def point = context.classLoader.loadClass("app.Point")
        def types = { String type, String method ->
            context.classLoader.loadClass("app.$type").declaredMethods.find { it.name == method && !it.bridge }.genericParameterTypes*.typeName
        }

        expect: "the methods are declared with the wildcards, so they are those of the interface"
        types("PointConverter", "write") == ["java.util.List<? extends app.Point>", "app.Point"]
        types("PointConverter", "read") == ["java.util.List<? super app.Point>", "java.lang.String"]
        types("PointConverter", "map") == ["java.util.function.Function<? super app.Point, ? extends R>",
                                           "java.util.Map<java.lang.String, ? extends java.util.List<? extends app.Point>[]>", "int[]"]
        types("PointConverter", "count") == ["java.util.List<app.Point>[]", "java.util.Map<java.lang.String, ? extends java.util.List<? super app.Point>>"]
        types("Converting", "write") == ["java.util.List<? extends V>", "V"]

        when: "Java calls them by the interface"
        def converter = getBean(context, "app.PointConverter")
        def read = converter.read([], "x=3")

        then:
        point.isInstance(read)
        context.classLoader.loadClass("overrides.Converter").writeWith(converter, read) == "x=3"

        cleanup:
        context.close()
    }

    void "methods with their own type variables, wildcard results and bounds that name themselves"() {
        given:
        java(BOOK, '''
package overrides;

public interface GenericQueryBuilder<P> {
    P build(String query);
}
''', '''
package overrides;

import java.util.List;
import java.util.function.Supplier;

public interface GenericQueryExecutor<T> {
    <P> P findOne(GenericQueryBuilder<P> builder);

    <P> List<P> findAll(GenericQueryBuilder<P> builder);

    <A, L extends List<A>> Supplier<L> informerFor(Class<A> apiType, Class<L> apiListType, String namespace);

    long count(T entity);
}
''', '''
package overrides;

public interface GenericItem {
    String getKind();
}
''', '''
package overrides;

import java.util.List;

public interface GenericItemList {
    List<? extends GenericItem> getItems();
}
''', '''
package overrides;

public interface RecursiveBuilder<T, B extends RecursiveBuilder<T, B>> {
    B name(String name);

    T build();
}
''', '''
package overrides;

public class StringBuilderLike implements RecursiveBuilder<String, StringBuilderLike> {
    private String name;

    @Override
    public StringBuilderLike name(String name) {
        this.name = name;
        return this;
    }

    @Override
    public String build() {
        return name;
    }
}
''')
        ApplicationContext context = buildContext('''
import type { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { Predicate } from "java:java.util.function";
import type { Book, GenericItem, GenericItemList, GenericQueryBuilder, GenericQueryExecutor, RecursiveBuilder } from "java:overrides";
import type { JavaClass } from "micronaut";

@Singleton
export class Executor implements GenericQueryExecutor.Required<Book> {
    findOne<P>(builder: GenericQueryBuilder<P>): P {
        return builder.build("one");
    }

    findAll<P>(builder: GenericQueryBuilder<P>): P[] {
        return [builder.build("first"), builder.build("second")];
    }

    informerFor(apiType: any, apiListType: any, namespace: string): () => any {
        return () => [namespace];
    }

    count(entity: Book): number {
        return 1;
    }
}

@Singleton
export class Item implements GenericItem {
    getKind(): string {
        return "typescript";
    }
}

@Singleton
export class ItemList implements GenericItemList {
    constructor(private readonly item: Item) {
    }

    getItems(): any {
        return [this.item];
    }
}

@Singleton
export class BookFilter implements Predicate.Required<Book> {
    test(book: Book): boolean {
        return book != null;
    }
}

@Singleton
export class RecursiveListener implements BeanCreatedEventListener<RecursiveBuilder<any, any>> {
    onCreated(event: BeanCreatedEvent<RecursiveBuilder<any, any>>): RecursiveBuilder<any, any> {
        return event.getBean().name("listened");
    }
}
''')
        def executor = getBean(context, "app.Executor")
        Class<?> builderType = context.classLoader.loadClass("overrides.GenericQueryBuilder")
        def builder = { String query -> query.toUpperCase() }.asType(builderType)
        def book = context.classLoader.loadClass("overrides.Book").newInstance()
        Predicate<Object> filter = context.getBean(Predicate)

        expect:
        executor.findOne(builder) == "ONE"
        executor.findAll(builder) == ["FIRST", "SECOND"]
        executor.informerFor(Object, List, "default").get() == ["default"]
        executor.count(null) == 1
        context.getBean(context.classLoader.loadClass("overrides.GenericItemList")).items*.kind == ["typescript"]

        and:
        context.getBeanDefinition(Predicate).getTypeArguments(Predicate)*.type*.name == ["overrides.Book"]
        filter.test(book)
        !filter.test(null)
        !Predicate.not(filter).test(book)

        and:
        context.getBeanDefinition(context.classLoader.loadClass("app.RecursiveListener"))
            .getTypeArguments(io.micronaut.context.event.BeanCreatedEventListener)*.type*.name == ["overrides.RecursiveBuilder"]

        cleanup:
        context.close()
    }

    void "default methods that are overridden, and those that are not, are what Java and TypeScript call"() {
        given:
        java('''
package overrides;

import java.util.List;

public interface Describable {
    String name();

    default String describe() {
        return "d:" + name();
    }

    default String describeWith(String prefix, int times) {
        return prefix.repeat(times) + name();
    }

    default List<String> describeAll(List<String> suffixes) {
        return suffixes.stream().map(suffix -> name() + suffix).toList();
    }

    default String outer() {
        return "o:" + inner();
    }

    default String inner() {
        return "j-inner:" + name();
    }

    default Describable self() {
        return this;
    }

    default int getOrder() {
        return 0;
    }
}
''', '''
package overrides;

public final class DescribableCaller {
    private DescribableCaller() {
    }

    public static String describe(Describable describable) {
        return describable.describe() + " " + describable.describeWith("x", 2) + " " + describable.getOrder() + " " + describable.outer();
    }
}
''')
        ApplicationContext context = buildContext('''
import type { ApplicationContext } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";
import { Describable, DescribableCaller } from "java:overrides";
import type { int } from "micronaut";

export interface Defaults extends Describable {
}

@Singleton
export class Defaults {
    name(): string {
        return "defaults";
    }
}

export interface Overriding extends Describable {
}

@Singleton
export class Overriding {
    name(): string {
        return "ts";
    }

    describe(): string {
        return `ts:${this.name()}`;
    }

    describeWith(prefix: string, times: int): string {
        return `ts:${prefix}${times}`;
    }

    inner(): string {
        return "ts-inner";
    }

    getOrder(): int {
        return 7;
    }
}

export interface Base extends Describable {
}

export class Base {
    constructor(protected readonly label: string = "base") {
    }

    name(): string {
        return this.label;
    }

    describeWith(prefix: string, times: int): string {
        return `base-with:${prefix}${times}`;
    }
}

@Singleton
export class Sub extends Base {
    constructor() {
        super("sub");
    }

    override name(): string {
        return "sub";
    }
}

@Singleton
export class Consumer {
    constructor(private readonly defaults: Defaults, private readonly overriding: Overriding, private readonly sub: Sub,
                private readonly context: ApplicationContext) {
    }

    injected(): string {
        return [this.defaults, this.overriding, this.sub].map(it => `${it.describe()} ${it.describeWith("x", 2)} ${it.getOrder()} ${it.outer()}`).join(" | ");
    }

    all(): string {
        return [...this.defaults.describeAll(["-a", "-b"])].join(" ");
    }

    identity(): boolean {
        return this.defaults.self() === this.defaults && this.context.getBean(Defaults) === this.defaults;
    }

    created(): string {
        return DescribableCaller.describe(new Base("plain"));
    }
}
''')
        def call = { String name -> context.classLoader.loadClass("overrides.DescribableCaller").describe(getBean(context, "app." + name)) }
        def consumer = getBean(context, "app.Consumer")

        expect: "from Java"
        call("Defaults") == "d:defaults xxdefaults 0 o:j-inner:defaults"
        call("Overriding") == "ts:ts ts:x2 7 o:ts-inner"
        call("Sub") == "d:sub base-with:x2 0 o:j-inner:sub"

        and: "a method the class does not write is not declared by its Java type"
        getBean(context, "app.Defaults").class.declaredMethods*.name.every { !(it in ["describe", "describeWith", "getOrder"]) }
        getBean(context, "app.Overriding").class.getDeclaredMethod("getOrder").returnType == int

        and: "from a class that is given the bean"
        consumer.injected() == ["Defaults", "Overriding", "Sub"].collect { call(it) }.join(" | ")
        consumer.all() == "defaults-a defaults-b"
        consumer.identity()

        and: "and of an object that TypeScript creates"
        consumer.created() == "d:plain base-with:x2 0 o:j-inner:plain"

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "the JavaScript object of a class that is no bean has no default methods: the call is no function")
    void "a default method of an object that TypeScript creates is called from TypeScript"() {
        given:
        java('''
package overrides;

public interface Named {
    String name();

    default String describe() {
        return "d:" + name();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { Named } from "java:overrides";

export interface Plain extends Named {
}

export class Plain {
    name(): string {
        return "plain";
    }
}

@Singleton
export class Creator {
    created(): string {
        return new Plain().describe();
    }
}
''')

        expect:
        getBean(context, "app.Creator").created() == "d:plain"

        cleanup:
        context.close()
    }

    void "an override has the boxed types of the method that is inherited, also where the framework implements it"() {
        given:
        java('''
package overrides;

import java.util.Optional;

public interface BoxedIdRepository<E, ID> {
    Optional<E> findById(ID id);

    void deleteById(ID id);

    long count();
}
''')
        String source = '''
import { InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Optional } from "java:java.util";
import type { BoxedIdRepository } from "java:overrides";
import { annotation, provided } from "micronaut";
import type { JavaOptional, int, long } from "micronaut";

@Introspected
export class Person {
    constructor(readonly id: int, readonly name: string) {
    }
}

@Singleton
@OneObject
export class PersonRepository implements BoxedIdRepository<Person, int> {
    private deleted: int[] = [];

    findById(id: int): JavaOptional<Person> {
        return Optional.of(new Person(id, `person-${id}`));
    }

    @Executable
    deleteById(id: int): void {
        this.deleted.push(id);
    }

    count(): long {
        return this.deleted.length;
    }
}

export const RepoIntro = annotation(Introduction);

@InterceptorBean(RepoIntro)
@Singleton
export class RepoInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return null;
    }
}

export interface IntroducedRepository extends BoxedIdRepository<Person, int> {
}

@RepoIntro
export abstract class IntroducedRepository {
    @Executable({ processOnStartup: true })
    deleteById(id: int): void {
        return provided();
    }
}
'''
        ApplicationContext context = buildContext(source)
        def repository = getBean(context, "app.PersonRepository")
        def definition = getBeanDefinition(context, "app.PersonRepository")
        def introduced = getBeanDefinition(context, "app.IntroducedRepository").executableMethods.findAll { it.methodName == "deleteById" }
        def declared = { String name -> repository.class.declaredMethods.findAll { it.name == name && !it.synthetic } }

        expect:
        declared("findById")*.parameterTypes == [[Integer] as Class[]]
        declared("deleteById")*.parameterTypes == [[Integer] as Class[]]
        definition.executableMethods.count { it.methodName == "deleteById" } == 1
        definition.executableMethods.find { it.methodName == "deleteById" }.arguments[0].type == Integer
        repository.findById(7).get().name == "person-7"

        when:
        repository.deleteById(3)

        then:
        repository.count() == 1L
        introduced.size() == 1
        introduced[0].arguments[0].type == Integer
        introduced[0].booleanValue(io.micronaut.context.annotation.Executable, "processOnStartup").get()

        cleanup:
        context.close()
    }

    void "a class where a Java method takes one, and one method for several of a Java interface"() {
        given:
        java('''
package overrides;

import java.util.ArrayList;
import java.util.List;

public class RoutingBase {
    public final List<String> routes = new ArrayList<>();

    public void open(String path, Class<?> view) {
        routes.add(path + "->" + view.getSimpleName());
    }

    public void open(String path, String text) {
        routes.add(path + "~" + text);
    }

    public RoutingBase $(String name) {
        routes.add("$" + name);
        return this;
    }

    public List<String> getRoutes() {
        return routes;
    }
}
''', '''
package overrides;

import java.util.List;

public interface OptionSource<T> {
    List<String> generate(Class<T> type);

    List<String> generate(T instance);
}
''', '''
package overrides;

public interface GenericHandler<T> {
    String handle(T value);
}
''', '''
package overrides;

public interface StringHandler {
    String handle(String value);
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { GenericHandler, OptionSource, RoutingBase, StringHandler } from "java:overrides";
import type { JavaClass, JavaList, int } from "micronaut";

@Singleton
export class LoginView {
}

@Singleton
export class Router extends RoutingBase {
    route(): void {
        this.open("login", LoginView);
        this.open("base", RoutingBase);
        this.open("text", "fallback");
    }
}

@Singleton
export class IntegerOptions implements OptionSource.Required<int> {
    generate(value: any): string[] {
        return typeof value === "number" ? [`instance:${value}`] : [`type:${value.getSimpleName()}`];
    }
}

@Singleton
export class BothHandler implements GenericHandler<string>, StringHandler {
    handle(value: string): string {
        return `handled:${value}`;
    }
}
''')
        def router = getBean(context, "app.Router")
        def options = getBean(context, "app.IntegerOptions")
        def both = getBean(context, "app.BothHandler")

        when:
        router.route()

        then: "a class of TypeScript and one of Java is a class"
        router.routes == ['login->LoginView', 'base->RoutingBase', 'text~fallback']
        router.$("button").routes.last() == '$button'

        and: "one method for two that are abstract"
        options.generate(Integer) == ["type:Integer"]
        options.generate(42) == ["instance:42"]
        both.class.declaredMethods.findAll { it.name == "handle" && !it.bridge }*.parameterTypes == [[String] as Class[]]
        both.handle("a") == "handled:a"

        cleanup:
        context.close()
    }

    void "the parameter types of a method choose the overload of a Java class it overrides"() {
        given:
        java('''
package overrides;

import java.util.List;

public class Rendering {
    public String render(String text) {
        return render(List.of(text.split("")));
    }

    public String render(List<String> values) {
        return "base:" + String.join("|", values);
    }

    public String describe(String text) {
        return "described:" + render(text);
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { Rendering } from "java:overrides";
import type { JavaList } from "micronaut";

@Singleton
export class ListRenderer extends Rendering {
    // @ts-expect-error the class writes one of the two overloads
    override render(values: JavaList<string>): string {
        return `ts:${[...values].join("|")}`;
    }
}
''')
        def renderer = getBean(context, "app.ListRenderer")

        expect:
        renderer.class.declaredMethods.findAll { it.name == "render" && !it.bridge }*.parameterTypes == [[List] as Class[]]
        renderer.render(["a", "b"]) == "ts:a|b"
        renderer.render("abc") == "ts:a|b|c"
        renderer.describe("abc") == "described:ts:a|b|c"

        cleanup:
        context.close()
    }

    void "a rest parameter is the varargs of Java, and a list where the class alone declares it"() {
        given:
        java('''
package overrides;

public interface MessageSender {
    int send(String topic, String... messages);
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { MessageSender } from "java:overrides";
import type { int } from "micronaut";

@Singleton
export class Sender implements MessageSender {
    send(topic: string, ...messages: string[]): int {
        return messages.length;
    }

    @Executable
    joined(separator: string, ...parts: string[]): string {
        return parts.join(separator);
    }
}
''')
        def sender = getBean(context, "app.Sender")

        expect:
        sender.send("topic", "one", "two") == 2
        sender.send("topic") == 0
        getBeanDefinition(context, "app.Sender").executableMethods.find { it.methodName == "joined" }.invoke(sender, "-", ["a", "b"]) == "a-b"

        cleanup:
        context.close()
    }

    void "an override of a method that declares checked exceptions declares them, and they reach Java as themselves"() {
        given:
        java('''
package overrides;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

public abstract class CheckedBase {
    private final List<String> initialized = new ArrayList<>();

    public void initialize(String channel, String name) throws IOException {
        if (channel == null) {
            throw new IOException("no channel for " + name);
        }
        initialized.add(channel + ":" + name);
    }

    public abstract String load(String key) throws IOException, TimeoutException;

    public void mark(String what) {
        initialized.add(what);
    }

    public List<String> initialized() {
        return initialized;
    }

    public String run(String key) {
        try {
            return load(key);
        } catch (IOException e) {
            return "io:" + e.getMessage();
        } catch (TimeoutException e) {
            return "timeout:" + e.getMessage();
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { IOException } from "java:java.io";
import { TimeoutException } from "java:java.util.concurrent";
import { Singleton } from "java:jakarta.inject";
import { CheckedBase } from "java:overrides";

@Singleton
export class Loader extends CheckedBase {
    override initialize(channel: string, name: string): void {
        super.initialize(channel, name);
        this.mark(`ts:${name}`);
    }

    load(key: string): string {
        switch (key) {
            case "io":
                throw new IOException(`boom ${key}`);
            case "timeout":
                throw new TimeoutException(`slow ${key}`);
            case "value":
                throw new RangeError(`bad ${key}`);
            default:
                return `loaded ${key}`;
        }
    }
}
''')
        def loader = getBean(context, "app.Loader")

        expect:
        loader.class.getMethod("initialize", String, String).exceptionTypes as List == [IOException]
        loader.class.getMethod("load", String).exceptionTypes as List == [IOException, TimeoutException]
        loader.run("ok") == "loaded ok"
        loader.run("io") == "io:boom io"
        loader.run("timeout") == "timeout:slow timeout"

        when:
        loader.initialize("c", "n")

        then:
        loader.initialized() == ["c:n", "ts:n"]

        when: "the method of the superclass throws"
        loader.initialize(null, "x")

        then:
        IOException io = thrown()
        io.message == "no channel for x"

        when:
        loader.load("value")

        then:
        RuntimeException e = thrown()
        e.message.contains("bad value")

        cleanup:
        context.close()
    }
}
