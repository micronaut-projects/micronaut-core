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
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.core.type.TypeHierarchies
import io.micronaut.core.type.TypeHierarchy
import spock.lang.PendingFeature

import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.util.concurrent.TimeUnit

/**
 * What passes between TypeScript and Java: values, maps, classes and graphs of objects, and the Java types of classes that
 * extend Java classes or are called from Java.
 */
class JavaHandoverSpec extends AbstractTypeScriptTypeElementSpec {

    void "a class extends a nested, a generic and a bounded Java class, and one whose constructor calls what it overrides"() {
        given:
        java('''
package bases;

public final class Services {
    private Services() {
    }

    public abstract static class ServiceBase {
        private final String name;

        protected ServiceBase(String name) {
            this.name = name;
        }

        public abstract String handle(String request);

        public String describe() {
            return name + ":" + handle("ping");
        }
    }
}
''', '''
package bases;

public abstract class GenericHolder<T> {
    private T value;

    public abstract T transform(T value);

    public T apply(T value) {
        this.value = transform(value);
        return this.value;
    }

    public T value() {
        return value;
    }
}
''', '''
package bases;

public abstract class ContentComposite<C extends ContentComposite.Part> {
    private C content;

    protected abstract C initContent();

    public C getContent() {
        if (content == null) {
            content = initContent();
        }
        return content;
    }

    public interface Part {
        String describe();
    }

    public static class Panel implements Part {
        private final String name;

        public Panel(String name) {
            this.name = name;
        }

        @Override
        public String describe() {
            return "panel:" + name;
        }
    }
}
''', '''
package bases;

public class LongBase {
    public final Long id;
    public final Double ratio;

    public LongBase(Long id, Double ratio) {
        this.id = id;
        this.ratio = ratio;
    }
}
''', '''
package bases;

public final class Collectors {
    private Collectors() {
    }

    public static class VarargsBase {
        private final java.util.List<String> items = new java.util.ArrayList<>();

        public void add(String... all) {
            items.addAll(java.util.List.of(all));
        }

        public int sum(String label, int... numbers) {
            int sum = java.util.Arrays.stream(numbers).sum();
            items.add(label + "=" + sum);
            return sum;
        }

        public java.util.List<String> getItems() {
            return items;
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Collectors, ContentComposite, GenericHolder, LongBase, Services } from "java:bases";
import type { int } from "micronaut";

@Singleton
export class Service extends Services.ServiceBase {
    constructor() {
        super("ts");
    }

    handle(request: string): string {
        return `pong:${request}`;
    }
}

@Singleton
export class Holder extends GenericHolder<string> {
    transform(value: string): string {
        return value.toUpperCase();
    }
}

@Singleton
export class View extends ContentComposite<ContentComposite.Panel> {
    protected initContent(): ContentComposite.Panel {
        return new ContentComposite.Panel("parameterized");
    }
}

@Singleton
export class Ided extends LongBase {
    constructor() {
        super(5, 2);
    }
}

@Singleton
export class Collector extends Collectors.VarargsBase {
    @Executable
    collect(): int {
        this.add();
        this.add("one");
        this.add("two", "three", "four");
        return this.sum("none") + this.sum("single", 1) + this.sum("several", 1, 2, 3);
    }
}
''')
        def service = getBean(context, "app.Service")
        def holder = getBean(context, "app.Holder")
        def view = getBean(context, "app.View")
        def ided = getBean(context, "app.Ided")
        def collector = getBean(context, "app.Collector")

        expect:
        service.handle("x") == "pong:x"
        service.describe() == "ts:pong:ping"
        context.classLoader.loadClass('bases.Services$ServiceBase').isInstance(service)
        holder.apply("abc") == "ABC"
        holder.value() == "ABC"
        view.content.describe() == "panel:parameterized"
        view.class.getDeclaredMethod("initContent").returnType.simpleName == "Panel"
        ided.id == 5L
        ided.ratio == 2.0d
        collector.collect() == 7
        collector.items == ["one", "two", "three", "four", "none=0", "single=1", "several=6"]

        cleanup:
        context.close()
    }

    void "the overload that a list, a set, a map, bytes and a class are given to"() {
        given:
        java('''
package handed;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class ResponseFactory {
    private ResponseFactory() {
    }

    public static String success(String name, Collection<String> roles) {
        return "collection:" + name + ":" + String.join(",", roles);
    }

    public static String success(String name, Map<String, Object> attributes) {
        return "map:" + name + ":" + attributes.size();
    }

    public static String describe(List<?> values) {
        return "list:" + values.size();
    }

    public static String describe(Map<?, ?> values) {
        return "map:" + values.size();
    }

    public static String read(byte[] payload) {
        return "bytes:" + new String(payload);
    }

    public static String search(Function<String, String> function, Class<?> type) {
        return "function:" + function.apply("q") + ":" + type.getName();
    }

    public static String search(String query, Class<?> type) {
        return "query:" + query + ":" + type.getName();
    }

    public static String classes(Class<?>... types) {
        return java.util.Arrays.stream(types).map(Class::getName).reduce((a, b) -> a + "," + b).orElse("none");
    }

    public static float[] floats(float... values) {
        return values;
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import type { BeanContext } from "java:io.micronaut.context";
import { Argument } from "java:io.micronaut.core.type";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { ResponseFactory } from "java:handed";
import type { bytes, int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }
}

export abstract class Greeter {
    abstract greet(): string;
}

@Singleton
@Named("english")
export class English extends Greeter {
    greet(): string {
        return "hello";
    }
}

@Singleton
@Named("french")
export class French extends Greeter {
    greet(): string {
        return "bonjour";
    }
}

@Singleton
export class Probe {
    constructor(private readonly context: BeanContext) {
    }

    overloads(): string {
        return [ResponseFactory.success("bob", ["A", "B"]), ResponseFactory.success("bob", new Set(["A"])), ResponseFactory.success("bob", { email: "bob" }),
            ResponseFactory.describe([1, 2, 3]), ResponseFactory.describe(new Map([["a", 1]])), ResponseFactory.read(new TextEncoder().encode("payload"))].join(" ");
    }

    read(payload: bytes): string {
        return ResponseFactory.read(payload);
    }

    classes(): string {
        return [ResponseFactory.search((q: string) => q + "!", Book), ResponseFactory.search("q", Book), ResponseFactory.classes(Book, Greeter), ResponseFactory.classes()].join(" ");
    }

    floats(): int {
        return ResponseFactory.floats(0.1, 0.2, 1).length;
    }

    arguments(): string {
        return [Argument.of(Book).getType().getName(), Argument.of(Book, "book").getName(), Argument.listOf(Book).getTypeString(true),
            Argument.mapOf(JavaString, Book).getTypeString(true), Argument.setOf(Greeter).getTypeString(true)].join(" ");
    }

    beans(): string {
        return [this.context.getBeansOfType(Greeter).size(), this.context.getBeansOfType(Argument.of(Greeter)).size(),
            this.context.getBean(Greeter, Qualifiers.byName("french")).greet(), this.context.getBean(English).greet(),
            this.context.containsBean(Greeter), this.context.getBeanDefinition(English).getBeanType().getName()].join(" ");
    }
}
''')
        def probe = getBean(context, "app.Probe")

        expect:
        probe.overloads() == "collection:bob:A,B collection:bob:A map:bob:1 list:3 map:1 bytes:payload"
        probe.read("payload".bytes) == "bytes:payload"
        probe.classes() == "function:q!:app.Book query:q:app.Book app.Book,app.Greeter none"
        probe.floats() == 3
        probe.arguments() == "app.Book book List<Book> Map<String, Book> Set<Greeter>"
        probe.beans() == "2 2 bonjour hello true app.English"

        cleanup:
        context.close()
    }

    void "maps with keys that are numbers and constants, bytes that may be absent, and a subclass where its base is declared"() {
        given:
        java('''
package keyed;

import java.util.Map;

public interface KeyedRegistry {
    Map<Integer, String> numbered(Map<Integer, String> entries);

    Map<Shade, String> shaded(Map<Shade, String> entries);

    enum Shade {
        LIGHT, DARK
    }
}
''')
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { KeyedRegistry } from "java:keyed";
import type { bytes, int } from "micronaut";

export enum Color {
    RED = "red",
    BLUE = "blue"
}

@Introspected
export class Point {
    constructor(readonly x: int, readonly y: int) {
    }
}

@Introspected
export class Location {
    colors: Map<Color, Point> = new Map();
    ids: Map<int, string> = new Map();
}

@Introspected
export class Animal {
    constructor(readonly name: string) {
    }
}

@Introspected
export class Cat extends Animal {
    constructor(name: string, readonly lives: int) {
        super(name);
    }
}

@Introspected
export class Snake extends Animal {
    constructor(name: string, readonly length: int) {
        super(name);
    }
}

@Singleton
export class Registry implements KeyedRegistry.Required {
    numbered(entries: any): Map<int, string> {
        const changed = new Map<int, string>();
        for (const entry of entries.entrySet()) {
            changed.set(entry.getKey() + 1, entry.getValue().toUpperCase());
        }
        return changed;
    }

    shaded(entries: any): Map<KeyedRegistry.Shade, string> {
        const changed = new Map<KeyedRegistry.Shade, string>();
        for (const entry of entries.entrySet()) {
            changed.set(entry.getKey() === KeyedRegistry.Shade.LIGHT ? KeyedRegistry.Shade.DARK : KeyedRegistry.Shade.LIGHT, entry.getValue());
        }
        return changed;
    }

    @Executable
    colored(colors: Map<Color, Point>): Map<Color, Point> {
        return new Map([...colors].map(([color, point]) => [color === Color.RED ? Color.BLUE : Color.RED, new Point(point.x + 1, point.y)]));
    }

    @Executable
    describe(location: Location): string {
        return `${[...location.colors].map(([color, point]) => `${color}=${point.x}`)}; ${[...location.ids].map(([id, name]) => `${id + 1}=${name}`)}`;
    }

    @Executable
    payload(present: boolean): bytes | null {
        return present ? new TextEncoder().encode("abc") : null;
    }

    @Executable
    echo(data: bytes | null): bytes | null {
        return data;
    }

    adopt(name: string): Animal {
        return new Cat(name, 9);
    }

    adoptAll(): Animal[] {
        return [new Cat("Tom", 9), new Snake("Kaa", 3)];
    }

    kind(animal: Animal): string {
        return `${animal.constructor.name} ${animal instanceof Cat ? animal.lives : "none"}`;
    }
}
''')
        def registry = getBean(context, "app.Registry")
        Class<?> shade = context.classLoader.loadClass('keyed.KeyedRegistry$Shade')
        Class<?> color = context.classLoader.loadClass("app.Color")
        def point = context.classLoader.loadClass("app.Point").getConstructor(int, int).newInstance(1, 2)
        def constant = { Class type, String name -> Enum.valueOf(type, name) }
        def location = getIntrospection(context, "app.Location").instantiate()
        location.colors = [(constant(color, "BLUE")): point]
        location.ids = [7: "seven"]
        Map colored = registry.colored([(constant(color, "RED")): point])

        expect:
        registry.numbered([1: "a", 2: "b"]) == [2: "A", 3: "B"]
        registry.shaded([(constant(shade, "LIGHT")): "light"]) == [(constant(shade, "DARK")): "light"]
        colored.keySet()[0] == constant(color, "BLUE")
        colored.values()[0].x == 2
        registry.describe(location) == "blue=1; 8=seven"

        and:
        getBeanDefinition(context, "app.Registry").findMethod("payload", boolean).get().returnType.type == byte[]
        registry.payload(true) == "abc".bytes
        registry.payload(false) == null
        registry.echo("xyz".bytes) == "xyz".bytes
        registry.echo(null) == null

        and:
        registry.adopt("Garfield").class.name == "app.Cat"
        registry.adopt("Garfield").lives == 9
        registry.adoptAll()*.class*.name == ["app.Cat", "app.Snake"]
        registry.kind(registry.adopt("Tom")) == "Cat 9"

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "an object that is data is copied for each place that holds it")
    void "one object in two places is one Java object"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Node {
    links: Node[] = [];

    constructor(readonly name: string) {
    }
}

@Singleton
export class Graph {
    twice(): Node[] {
        const joe = new Node("Joe");
        return [joe, joe];
    }

    linked(): Node {
        const joe = new Node("Joe");
        const fred = new Node("Fred");
        fred.links = [joe, joe];
        return fred;
    }
}
''')
        def graph = getBean(context, "app.Graph")
        def twice = graph.twice()
        def linked = graph.linked()

        expect:
        twice[0].is(twice[1])
        linked.links[0].is(linked.links[1])

        cleanup:
        context.close()
    }

    void "the methods of a class that is no bean are methods of its Java type, with the names Java can declare"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export class Texts {
    shout(text: string): string {
        return text.toUpperCase();
    }

    repeat(text: string, times: int): string {
        return text.repeat(times);
    }

    untyped(): any {
        return "texts";
    }

    reset(): void {
    }

    private hidden(): string {
        return "hidden";
    }

    singleton<S>(item: S): S[] {
        return [item];
    }

    notify(): string {
        return "notified";
    }

    default(): string {
        return "default";
    }

    static whisper(text: string): string {
        return text.toLowerCase();
    }
}

export class Named {
    constructor(private readonly name: string) {
    }

    toString(): string {
        return `named ${this.name}`;
    }
}

export class Inheriting extends Named {
}

@Singleton
export class Maker {
    texts(): Texts {
        return new Texts();
    }

    named(): Named {
        return new Named("x");
    }

    inheriting(): Named {
        return new Inheriting("y");
    }

    toString(): string {
        return "a maker";
    }

    own(): string {
        return new Texts().notify() + new Texts().default();
    }
}
''')
        def maker = getBean(context, "app.Maker")
        def texts = maker.texts()
        Class<?> type = context.classLoader.loadClass("app.Texts")
        def singleton = type.getMethod("singleton", Object)

        expect:
        texts.shout("hello") == "HELLO"
        texts.repeat("ab", 2) == "abab"
        type.getMethod("untyped").returnType == Object
        texts.untyped() == "texts"
        type.getMethod("reset").returnType == void
        type.methods*.name.every { it != "hidden" }
        singleton.typeParameters*.name == ["S"]
        singleton.genericReturnType.toString() == "java.util.List<S>"
        texts.singleton("one") == ["one"]
        Modifier.isStatic(type.getMethod("whisper", String).modifiers)
        type.getMethod("whisper", String).invoke(null, "HELLO") == "hello"

        and: "a method of a name that Java does not let it have is one of TypeScript alone"
        type.declaredMethods*.name.intersect(["notify", "default"]).empty
        maker.own() == "notifieddefault"

        and: "toString, also of a bean and one that is inherited"
        maker.named().toString() == "named x"
        maker.inheriting().toString() == "named y"
        maker.toString() == "a maker"

        cleanup:
        context.close()
    }

    void "a source that a visitor generates calls the methods of a bean"() {
        given:
        java('''
package calls;

public interface Shouter {
    String shout(String text);
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { Shouter } from "java:calls";

@Singleton
export class Shouting implements Shouter {
    shout(text: string): string {
        return text.toUpperCase() + "!";
    }
}
''')
        def shouter = context.getBean(context.classLoader.loadClass("calls.Shouter"))

        expect: "from any thread, as Java code the bean is handed to calls it"
        java.util.concurrent.CompletableFuture.supplyAsync { shouter.shout("hey") }.get(5, TimeUnit.SECONDS) == "HEY!"

        cleanup:
        context.close()
    }

    void "a class of a file of services is refused outside an application, and says why"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { Supplier } from "java:java.util.function";

export class Contribution implements Supplier<string> {
    get(): string {
        return "contribution";
    }
}

@Singleton
export class Other {
}
''')

        when:
        context.classLoader.loadClass("app.Contribution").getConstructor().newInstance().get()

        then:
        Exception e = thrown()
        e.message.contains("Contribution") && e.message.contains("event loops")

        cleanup:
        context.close()
    }

    void "the recorded hierarchy of random classes is the one of their Java types (seed #seed)"() {
        given:
        def random = new Random(seed)
        List<String> classes = []
        StringBuilder source = new StringBuilder('''
import { TypeHierarchyImport } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

export interface Top<A> { top(): string; }
export interface Left<A> extends Top<A> { left(): string; }
export interface Right<A, B> { right(): string; }

export abstract class Base<A> { }
export abstract class Middle<A, B> extends Base<A[]> { }
''')
        Closure<String> type
        type = { List<String> variables, int depth ->
            List<String> leaves = ["string", "int", "boolean"] + variables + variables
            if (depth > 2 || random.nextInt(3) > 0) {
                return leaves[random.nextInt(leaves.size())]
            }
            switch (random.nextInt(4)) {
                case 0: return type(variables, depth + 1) + "[]"
                case 1: return "Map<string, " + type(variables, depth + 1) + ">"
                case 2: return "Set<" + type(variables, depth + 1) + ">"
                default: return "Base<" + type(variables, depth + 1) + ">"
            }
        }
        (1..15).each { int index ->
            List<String> variables = ["T", "U"].take(random.nextInt(3))
            String superclass = random.nextBoolean() ? "Base<${type(variables, 0)}>" : "Middle<${type(variables, 0)}, ${type(variables, 0)}>"
            List<String> interfaces = []
            if (random.nextBoolean()) {
                interfaces << "Left<${type(variables, 0)}>"
            }
            if (random.nextBoolean()) {
                interfaces << "Right<${type(variables, 0)}, ${type(variables, 0)}>"
            }
            String name = "C" + index
            classes << name
            source << "\n@TypeHierarchyImport\nexport abstract class $name${variables ? '<' + variables.join(', ') + '>' : ''} extends $superclass" +
                (interfaces ? " implements " + interfaces.join(", ") : "") + " {\n"
            interfaces.each {
                source << (it.startsWith("Left") ? "    abstract top(): string;\n    abstract left(): string;\n" : "    abstract right(): string;\n")
            }
            source << "}\n"
        }
        ClassLoader classLoader = buildTypeScriptClassLoader("fuzz", source.toString())
        Closure<String> reflected
        reflected = { Type of ->
            if (of instanceof ParameterizedType) {
                return of.rawType.simpleName + "<" + of.actualTypeArguments.collect { reflected(it) }.join(", ") + ">"
            }
            if (of instanceof GenericArrayType) {
                return reflected(of.genericComponentType) + "[]"
            }
            return of instanceof Class ? of.simpleName : of.typeName
        }
        Closure<String> recorded
        recorded = { Argument<?> of ->
            of instanceof GenericPlaceholder ? of.variableName
                : of.type.simpleName + (of.typeParameters.length == 0 ? "" : "<" + of.typeParameters.collect { recorded(it) }.join(", ") + ">")
        }

        expect:
        classes.each { String name ->
            Class<?> type2 = classLoader.loadClass("fuzz." + name)
            def record = (TypeHierarchy) classLoader.loadClass(TypeHierarchies.recordClassName(type2.name, "fuzz", name)).getConstructor().newInstance()
            assert record.type == type2
            assert record.typeVariables*.variableName == type2.typeParameters*.name
            assert recorded(record.genericSuperclass.get()) == reflected(type2.genericSuperclass)
            assert record.genericInterfaces.collect { recorded(it) } == type2.genericInterfaces.collect { reflected(it) }
        }

        where:
        seed << [1, 2, 3]
    }
}
