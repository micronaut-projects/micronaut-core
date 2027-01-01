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

/**
 * A method with a rest parameter, which Java calls with a list, or with the array of the Java method it implements.
 */
class RestParameterSpec extends AbstractTypeScriptTypeElementSpec {

    void "a rest parameter is given what the list or the array of Java holds"() {
        given:
        java('''
package beside;

public interface Joiner {
    String join(String separator, String... parts);

    int sum(int... numbers);
}
''')
        ApplicationContext context = buildContext('''
import { Joiner } from "java:beside";
import { Bean, Executable, Factory } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }

    describe(...words: string[]): string {
        return `${this.title} ${words.join(" ")}`;
    }
}

export interface Part {
    name(): string;
}

@Singleton
export class First implements Part {
    name(): string {
        return "first";
    }
}

@Singleton
export class Second implements Part {
    name(): string {
        return "second";
    }
}

@Singleton
export class Names implements Joiner {
    private injected = 0;

    @Inject
    set(...parts: Part[]): void {
        this.injected = parts.length;
    }

    join(separator: string, ...parts: string[]): string {
        return parts.join(separator);
    }

    sum(...numbers: int[]): int {
        return numbers.reduce((sum, number) => sum + number, 0);
    }

    @Executable
    count(first: string, ...others: string[]): int {
        return others.length;
    }

    titles(...books: Book[]): string {
        return books.map(book => `${book.title} ${book instanceof Book}`).join();
    }

    async later(...names: string[]): Promise<string> {
        return names.join();
    }

    total(): int {
        return this.injected;
    }

    static joined(...names: string[]): string {
        return names.join("+");
    }
}

export class Shelf {
    constructor(readonly names: string) {
    }

    all(): string {
        return this.names;
    }
}

@Factory
export class Shelves {
    @Bean
    shelf(...parts: Part[]): Shelf {
        return new Shelf(parts.map(part => part.name()).sort().join());
    }
}
''')
        def names = getBean(context, "app.Names")
        def book = context.classLoader.loadClass("app.Book")

        expect: "the array of a Java method"
        names.join("-", "a", "b", "c") == "a-b-c"
        names.join("-") == ""
        names.sum(1, 2, 3) == 6

        and: "a list"
        names.count("a", ["b", "c"]) == 2
        names.count("a", []) == 0
        getBeanDefinition(context, "app.Names").getRequiredMethod("count", String, List).invoke(names, "a", ["b"]) == 1

        and: "data, a promise, a static method, and a method of data"
        names.titles([book.newInstance("Dune"), book.newInstance("Emma")]) == "Dune true,Emma true"
        names.later(["x", "y"]).toCompletableFuture().get() == "x,y"
        context.classLoader.loadClass("app.Names").joined(["x", "y"]) == "x+y"
        book.newInstance("Dune").describe(["is", "long"]) == "Dune is long"

        and: "beans that are injected"
        names.total() == 2
        getBean(context, "app.Shelf").all() == "first,second"

        cleanup:
        context?.close()
    }

    void "a method the framework implements is given what a rest parameter takes"() {
        given:
        java('''
package beside;

import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.Introduction;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.inject.Singleton;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

public class Sending {
    @Introduction
    public @interface Sender {
    }

    public interface Mailer {
        String post(String to, String... parts);
    }

    @Singleton
    @InterceptorBean(Sender.class)
    public static class SendingInterceptor implements MethodInterceptor<Object, Object> {
        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            List<String> given = new ArrayList<>();
            for (Object value : context.getParameterValues()) {
                given.add(value instanceof int[] numbers ? Arrays.toString(numbers)
                    : value instanceof Object[] array ? Arrays.toString(array)
                    : value instanceof Collection<?> items ? items.stream().map(item -> item instanceof Collection<?> || item instanceof String || item instanceof Number ? item.toString() : item.getClass().getSimpleName()).toList().toString()
                    : String.valueOf(value));
            }
            return context.getMethodName() + given;
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { Sending } from "java:beside";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";

export const Sender = annotation(Sending.Sender);

@Introspected
export class Book {
    constructor(readonly title: string) {
    }
}

@Sender
@Singleton
export abstract class Client implements Sending.Mailer {
    books(...books: Book[]): string {
        return provided();
    }

    names(topic: string, ...names: string[]): string {
        return provided();
    }

    numbers(...numbers: int[]): string {
        return provided();
    }

    lists(...lists: string[][]): string {
        return provided();
    }

    abstract post(to: string, ...parts: string[]): string;
}

@Singleton
export class Caller {
    constructor(private readonly client: Client, private readonly mailer: Sending.Mailer) {
    }

    all(): string[] {
        return [
            this.client.books(),
            this.client.books(new Book("a")),
            this.client.books(new Book("a"), new Book("b")),
            this.client.names("t"),
            this.client.names("t", "a"),
            this.client.names("t", "a", "b"),
            this.client.numbers(1, 2),
            this.client.lists(["a", "b"]),
            this.client.lists(["a"], ["b"]),
            this.client.post("x"),
            this.client.post("x", "a", "b"),
            this.mailer.post("x", "a", "b"),
        ];
    }
}
''')

        expect:
        getBean(context, "app.Caller").all() == [
            "books[[]]",
            "books[[Book]]",
            "books[[Book, Book]]",
            "names[t, []]",
            "names[t, [a]]",
            "names[t, [a, b]]",
            "numbers[[1, 2]]",
            "lists[[[a, b]]]",
            "lists[[[a], [b]]]",
            "post[x, []]",
            "post[x, [a, b]]",
            "post[x, [a, b]]",
        ]

        cleanup:
        context?.close()
    }

    void "a blocking method of a Java object is given what its varargs take"() {
        given:
        java('''
package beside;

import io.micronaut.core.annotation.Blocking;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.async.annotation.SingleResult;
import io.micronaut.core.async.publisher.Publishers;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;

@Singleton
public class Store {
    @Introspected
    public record Item(String name) {
    }

    @Blocking
    public String keys(String prefix, String... keys) {
        return prefix + String.join(",", keys);
    }

    @Blocking
    public int total(int... numbers) {
        return java.util.stream.IntStream.of(numbers).sum();
    }

    @Blocking
    public String find(String key) {
        return "one " + key;
    }

    @Blocking
    public String find(String... keys) {
        return "many " + String.join(",", keys);
    }

    public String look(String key) {
        return "here " + key;
    }

    @Blocking
    public String look(String... keys) {
        return "elsewhere " + String.join(",", keys);
    }

    @Blocking
    public String mail(Object... values) {
        return "any " + values.length;
    }

    public String mail(String... values) {
        return "strings " + values.length;
    }

    @Blocking
    public String pack(Object... values) {
        return "any " + values.length;
    }

    @Blocking
    public String pack(Object first, String... others) {
        return "strings " + others.length;
    }

    public String list() {
        return "none";
    }

    @SingleResult
    public Publisher<String> list(String... keys) {
        return Publishers.just("many " + String.join(",", keys));
    }

    public String pick(int number) {
        return "number " + number;
    }

    @SingleResult
    public Publisher<String> pick(String... keys) {
        return Publishers.just("many " + String.join(",", keys));
    }

    public String show(String... keys) {
        return "strings " + keys.length;
    }

    @Blocking
    public String show(boolean flag) {
        return "flag " + flag;
    }

    private String show(int number) {
        return "hidden " + number;
    }

    @Blocking
    public String kind(Object value) {
        return "one";
    }

    @Blocking
    public String kind(Class<?>... types) {
        return "types " + types.length;
    }

    @Blocking
    public String sum(long... numbers) {
        return "long " + numbers.length;
    }

    public String sum(int... numbers) {
        return "int " + numbers.length;
    }

    @Blocking
    public String run(java.util.function.Supplier<java.util.concurrent.CompletionStage<String>>... tasks) {
        StringBuilder results = new StringBuilder();
        for (java.util.function.Supplier<java.util.concurrent.CompletionStage<String>> task : tasks) {
            results.append(task.get().toCompletableFuture().join());
        }
        return results.toString();
    }

    @Blocking
    public String send(Object... values) {
        return "any " + values.length;
    }

    @Blocking
    public String send(String first, String... others) {
        return "strings " + first + String.join(",", others);
    }

    @Blocking
    public String save(Item... items) {
        return java.util.stream.Stream.of(items).map(Item::name).collect(java.util.stream.Collectors.joining(","));
    }
}
''')
        ApplicationContext context = buildContext('''
import { Store } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Keys {
    constructor(private readonly store: Store) {
    }

    async all(): Promise<string[]> {
        return [
            await this.store.keys("x"),
            await this.store.keys("x", "a"),
            await this.store.keys("x", "a", "b"),
            String(await this.store.total(1, 2)),
            String(await this.store.total()),
            await this.store.find("a"),
            await this.store.find("a", "b"),
            this.store.look("a"),
            await this.store.look("a", "b"),
            this.store.mail("a"),
            await this.store.mail(1, "a"),
            await this.store.pack(1),
            this.store.list(),
            String(await this.store.list("a", "b")),
            this.store.pick(1),
            String(await this.store.pick("a")),
            this.store.show("a"),
            await this.store.show(true),
            await this.store.kind(Store),
            await this.store.kind(Store, Store.Item),
            await this.store.sum(),
            await this.store.sum(1, 2),
            await this.store.run(async () => "a", async () => "b"),
            await this.store.send("a", "b"),
            await this.store.send(1, "b"),
            await this.store.save(new Store.Item("a"), new Store.Item("b")),
        ];
    }
}
''')

        expect:
        getBean(context, "app.Keys").all().toCompletableFuture().get() == ["x", "xa", "xa,b", "3", "0", "one a", "many a,b", "here a", "elsewhere a,b", "strings 1", "any 2", "strings 0", "none", "many a,b", "number 1", "many a", "strings 1", "flag true", "one", "types 2", "int 0", "int 2", "ab", "strings ab", "any 2", "a,b"]

        cleanup:
        context?.close()
    }
}
