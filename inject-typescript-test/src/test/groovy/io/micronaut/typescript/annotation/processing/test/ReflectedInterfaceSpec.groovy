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
import io.micronaut.context.annotation.Requires
import jakarta.inject.Named

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * An abstract class whose methods a framework implements from its Java type, and reads by reflection there, is a Java
 * interface that carries the annotations of the source: what {@code @AllowsReflection} asks of a compiler.
 */
class ReflectedInterfaceSpec extends AbstractTypeScriptTypeElementSpec {

    void "an abstract class that a framework reads by reflection is a Java interface with its annotations"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";
import { provided } from "micronaut";

@AllowsReflection
@Named("friend")
export abstract class Friend {
    @Named("chat")
    chat(@Named("message") message: string, times: number): string {
        return provided();
    }
}

@Named("plain")
export abstract class Plain {
    @Named("chat")
    chat(message: string): string {
        return provided();
    }
}
''')
        Class<?> friend = loader.loadClass("app.Friend")
        def chat = friend.getMethod("chat", String, double)

        then: "an interface, since a proxy of the JDK implements nothing else"
        friend.isInterface()

        and: "with the annotations of the class, of the method and of its parameters"
        friend.getAnnotation(Named).value() == "friend"
        chat.getAnnotation(Named).value() == "chat"
        chat.parameters[0].getAnnotation(Named).value() == "message"
        chat.parameters[1].annotations.length == 0

        and: "a class without the hint is the class it was, without them"
        !loader.loadClass("app.Plain").isInterface()
        loader.loadClass("app.Plain").getAnnotation(Named) == null
    }

    void "a static method is one of the Java interface, with its annotations, and runs in TypeScript"() {
        given:
        def context = buildContext('''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";

// an application that has a bean written in TypeScript runs it
@Singleton
export class Running {
}

@AllowsReflection
export abstract class Agent {
    chat(message: string): string {
        return provided();
    }

    @Named("greeting")
    static greeting(@Named("who") name: string): string {
        return `Hello ${name}`;
    }

    static async words(text: string): Promise<string[]> {
        return text.split(" ");
    }

    static reversed(words: string[]): string[] {
        return [...words].reverse();
    }
}
''')
        Class<?> agent = context.classLoader.loadClass("app.Agent")
        def greeting = agent.getMethod("greeting", String)

        expect:
        agent.isInterface()
        greeting.getAnnotation(Named).value() == "greeting"
        greeting.parameters[0].getAnnotation(Named).value() == "who"
        greeting.invoke(null, "Ada") == "Hello Ada"
        agent.getMethod("reversed", List).invoke(null, ["a", "b"]) == ["b", "a"]
        agent.getMethod("words", String).invoke(null, "a b").toCompletableFuture().get(10, TimeUnit.SECONDS) == ["a", "b"]

        cleanup:
        context.close()
    }

    void "a class that another one extends stays a class, whatever it is marked"() {
        given:
        def context = buildContext('''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@AllowsReflection
export abstract class Agent {
    abstract chat(message: string): string;

    static greeting(name: string): string {
        return `Hello ${name}`;
    }
}

@Singleton
export class Greeter extends Agent {
    chat(message: string): string {
        return Agent.greeting(message);
    }
}
''')

        expect:
        !context.classLoader.loadClass("app.Agent").isInterface()
        getBean(context, "app.Greeter").chat("Ada") == "Hello Ada"

        cleanup:
        context.close()
    }

    void "a class that implements it implements the Java interface"() {
        given:
        def context = buildContext('''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Inject, Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { provided } from "micronaut";

@AllowsReflection
export abstract class Shelf {
    @Named("books")
    books(@Named("first") limit: int | null, genre: string): string[] {
        return provided();
    }

    count(): number {
        return provided();
    }
}

// takes fewer parameters, and declares an int for a number
@Singleton
export class PoetryShelf implements Shelf {
    books(limit: int | null): string[] {
        return ["Emma", "Persuasion"].slice(0, limit ?? 2);
    }

    count(): int {
        return 2;
    }
}

@Singleton
export class Library {
    @Inject
    shelf!: Shelf;

    first(): string {
        return this.shelf.books(1, "poetry").join();
    }
}
''')
        Class<?> shelf = context.classLoader.loadClass("app.Shelf")
        Class<?> poetry = context.classLoader.loadClass("app.PoetryShelf")

        expect: "with the annotations on the interface, where a processor finds them as for Java"
        shelf.isInterface()
        poetry.interfaces.contains(shelf)
        shelf.getMethod("books", Integer, String).getAnnotation(Named).value() == "books"
        context.getBeanDefinition(poetry).beanType == poetry

        and: "so Java calls the class as one"
        def bean = context.getBean(shelf)
        poetry.isInstance(bean)
        bean.books(null, "poetry") == ["Emma", "Persuasion"]
        bean.books(1, "poetry") == ["Emma"]
        bean.count() == 2

        and: "and TypeScript is given it"
        getBean(context, "app.Library").first() == "Emma"

        cleanup:
        context.close()
    }

    void "a class that implements a class that stays a class has only its shape"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { Singleton } from "java:jakarta.inject";

export abstract class Shelf {
    abstract count(): number;
}

@Singleton
export class PoetryShelf implements Shelf {
    count(): number {
        return 2;
    }
}
''')

        then:
        !loader.loadClass("app.Shelf").isInterface()
        !loader.loadClass("app.Shelf").isAssignableFrom(loader.loadClass("app.PoetryShelf"))
    }

    void "an annotation of the class names classes and constants of other packages"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { Requires } from "java:io.micronaut.context.annotation";
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { ConversionService } from "java:io.micronaut.core.convert";
import { BeanContext } from "java:io.micronaut.context";
import { provided } from "micronaut";

@AllowsReflection
@Requires({ beans: [ConversionService], missing: [BeanContext], sdk: Requires.Sdk.JAVA })
export abstract class Agent {
    chat(message: string): string {
        return provided();
    }
}
''')
        def requires = loader.loadClass("app.Agent").getAnnotation(Requires)

        then:
        requires.beans()*.name == ["io.micronaut.core.convert.ConversionService"]
        requires.missing()*.name == ["io.micronaut.context.BeanContext"]
        requires.sdk() == Requires.Sdk.JAVA
    }

    void "an object that a method is called with is what an injected one is"() {
        given:
        java('''
package stores;

import io.micronaut.core.annotation.Blocking;

public interface Store<T> {
    T find(String name);

    @Blocking
    String load(T value);
}
''', '''
package stores;

import io.micronaut.core.annotation.Blocking;

public interface Lookup {
    @Blocking
    String thread();
}
''', '''
package stores;

public record Holder<T>(T held) {
    public T get() {
        return held;
    }
}
''', '''
package stores;

import jakarta.inject.Singleton;

@Singleton
public class Threads {
    @io.micronaut.core.annotation.Blocking
    public String current() {
        return Thread.currentThread().getName();
    }
}
''')
        def context = buildContext('''
import { Factory } from "java:io.micronaut.context.annotation";
import { AllowsReflection, Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Holder, Lookup, Store, Threads } from "java:stores";
import { provided } from "micronaut";

export enum Team {
    BILLING = "billing",
    SUPPORT = "support"
}

@Introspected
export class Ticket {
    constructor(readonly title: string, readonly team: Team) {
    }

    label(): string {
        return `${this.title} for ${this.team}`;
    }
}

@AllowsReflection
export abstract class Triage {
    route(ticket: Ticket): Team {
        return provided();
    }

    choose(ticket: Ticket): Holder<Team> {
        return provided();
    }
}

export class Decision {
    constructor(private readonly text: string) {
    }

    read(): string {
        return this.text;
    }
}

@Factory
export class Decisions {
    @Singleton
    decision(triage: Triage): Decision {
        return new Decision(String(triage.route(new Ticket("made", Team.SUPPORT)) === Team.BILLING));
    }
}

@Singleton
export class Desk {
    private prepared = "";

    @Inject
    triage!: Triage;

    @Inject
    prepare(triage: Triage): void {
        this.prepared = String(triage.route(new Ticket("early", Team.SUPPORT)) === Team.BILLING);
    }

    async seen(triage: Triage, store: Store<Ticket>, threads: Threads): Promise<string[]> {
        const loaded = store.load(new Ticket("own", Team.BILLING));
        return [
            this.prepared,
            String(triage.route(store.find("a")) === Team.BILLING),
            String(triage.choose(store.find("b")).get() === Team.BILLING),
            String(this.triage.choose(store.find("c")).get() === Team.BILLING),
            String(loaded instanceof Promise),
            await loaded,
            String((await threads.current()).includes("typescript-loop")),
            this.pass(store)
        ];
    }

    pass(store: Store<Ticket> | null): string {
        return store === null ? "none" : store.find("passed").label();
    }

    async looked(lookup: Lookup): Promise<string> {
        const name = lookup.thread();
        return `${name instanceof Promise} ${(await name).includes("typescript-loop")}`;
    }

    held(teams: Holder<Team>): boolean {
        return teams.get() === Team.SUPPORT;
    }

    give(store: Store<Ticket>): Store<Ticket> {
        return store;
    }
}
''')
        ClassLoader loader = context.classLoader
        Class<?> triage = loader.loadClass("app.Triage")
        Class<?> store = loader.loadClass("stores.Store")
        Class<?> ticket = loader.loadClass("app.Ticket")
        Class<?> team = loader.loadClass("app.Team")
        def billing = team.enumConstants.find { it.name() == "BILLING" }
        List<Object> given = []
        def object = { Class<?> type, Closure<Object> calls ->
            Proxy.newProxyInstance(loader, [type] as Class<?>[], { proxy, method, arguments ->
                switch (method.name) {
                    case "hashCode": return System.identityHashCode(proxy)
                    case "equals": return proxy.is(arguments[0])
                    case "toString": return type.name
                    default: return calls(method.name, arguments)
                }
            } as InvocationHandler)
        }
        def tickets = object(store) { String name, Object[] arguments ->
            given << arguments[0]
            name == "find" ? ticket.getConstructor(String, team).newInstance(arguments[0], billing) : arguments[0].title
        }
        context.registerSingleton((Class<Object>) triage, object(triage) { String name, Object[] arguments ->
            given << arguments[0]
            name == "route" ? billing : loader.loadClass("stores.Holder").getConstructor(Object).newInstance(billing)
        })
        def desk = getBean(context, "app.Desk")

        when: "the parameters of a method that Java calls"
        def seen = desk.seen(context.getBean(triage), tickets, context.getBean(loader.loadClass("stores.Threads"))).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        seen == ["true", "true", "true", "true", "true", "own", "false", "passed for billing"]
        given.findAll { !(it instanceof String) }.every { ticket.isInstance(it) }

        and: "of a method of a factory"
        getBean(context, "app.Decision").read() == "true"

        and: "nothing stays nothing, and Java is given its own object back"
        desk.pass(null) == "none"
        desk.give(tickets).is(tickets)

        and: "the only method of an interface may block as well"
        def lookup = loader.loadClass("stores.Lookup")
        desk.looked(object(lookup) { String name, Object[] arguments -> Thread.currentThread().name }).toCompletableFuture().get(10, TimeUnit.SECONDS) == "true false"

        and: "an object that holds a member of an enum hands out the value TypeScript has for it"
        desk.held(loader.loadClass("stores.Holder").getConstructor(Object).newInstance(team.enumConstants.find { it.name() == "SUPPORT" }))

        cleanup:
        context.close()
    }

    void "what the framework returns for a method of the class is what TypeScript declares"() {
        given:
        def context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";

export enum Team {
    BILLING = "billing",
    SUPPORT = "support"
}

@Introspected
export class Ticket {
    constructor(readonly title: string, readonly team: Team) {
    }

    label(): string {
        return `${this.title} for ${this.team}`;
    }
}

@AllowsReflection
export abstract class Triage {
    route(message: string): Team {
        return provided();
    }

    later(message: string): Promise<Team> {
        return provided();
    }

    list(teams: Team[]): Ticket[] {
        return provided();
    }

    counts(): Map<string, number> {
        return provided();
    }

    first(ticket: Ticket): Ticket | null {
        return provided();
    }

    echo(message: string): string {
        return provided();
    }
}

@Singleton
export class Desk {
    @Inject
    triage!: Triage;

    constructor(private readonly given: Triage) {
    }

    async seen(): Promise<string[]> {
        const seen: string[] = [];
        for (const triage of [this.given, this.triage]) {
            const tickets = triage.list([Team.SUPPORT, Team.BILLING]);
            seen.push(
                String(triage.route("refund") === Team.BILLING),
                String(await triage.later("refund") === Team.BILLING),
                String(tickets instanceof Array),
                tickets.map(ticket => ticket.label()).join(),
                String(triage.counts().get("open")),
                triage.first(new Ticket("own", Team.SUPPORT))?.label() ?? "none",
                triage.echo("hello"));
        }
        return seen;
    }
}
''')
        Class<?> triage = context.classLoader.loadClass("app.Triage")
        Class<?> team = context.classLoader.loadClass("app.Team")
        Class<?> ticket = context.classLoader.loadClass("app.Ticket")
        def billing = team.enumConstants.find { it.name() == "BILLING" }
        List<Object> given = []
        def handler = { proxy, method, arguments ->
            switch (method.name) {
                case "route": return billing
                case "later": return CompletableFuture.completedFuture(billing)
                case "list":
                    given << arguments[0]
                    return arguments[0].collect { ticket.getConstructor(String, team).newInstance("t", it) }
                case "counts": return [open: 2d]
                case "first":
                    given << arguments[0]
                    return arguments[0]
                case "echo": return arguments[0]
                case "hashCode": return 1
                case "equals": return proxy.is(arguments[0])
                default: return "triage"
            }
        } as InvocationHandler
        context.registerSingleton((Class<Object>) triage, Proxy.newProxyInstance(context.classLoader, [triage] as Class<?>[], handler))

        when:
        def seen = getBean(context, "app.Desk").seen().toCompletableFuture().get(10, TimeUnit.SECONDS)

        then: "through the constructor and through a field"
        seen == ["true", "true", "true", "t for support,t for billing", "2", "own for support", "hello"] * 2

        and: "and Java is given what the Java type declares"
        given[0]*.name() == ["SUPPORT", "BILLING"]
        given[0].every { team.isInstance(it) }
        ticket.isInstance(given[1])

        cleanup:
        context.close()
    }

    void "a bean that a framework reads by reflection has its annotations, and is one bean"() {
        given:
        java('''
package events;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Retention(RetentionPolicy.RUNTIME)
public @interface Events {
    Event.Type[] value();
}
''', '''
package events;

public interface Event {
    enum Type { INSERTED, UPDATED, REMOVED }
}
''', '''
package events;

public @interface Unkept {
}
''', '''
package events;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Stored {
}
''')
        ApplicationContext context = buildContext('''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Event, Events, Stored, Unkept } from "java:events";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
export class Counter {
    next(): string {
        return "counted";
    }
}

@Singleton
@Named("listener")
@AllowsReflection
@Unkept
@Events([Event.Type.INSERTED, Event.Type.REMOVED])
export class Listener {
    constructor(@Stored private readonly counter: Counter) {
    }

    // a text that looks like a name the build gives a type for a while
    @Named("JavaTypeNamed0x4142")
    text(): string {
        return "text";
    }

    @Named("told")
    told(@Named("event") event: string): string {
        return `${event} ${this.counter.next()}`;
    }

    @Named("created")
    static created(@Named("name") name: string): string {
        return `created ${name}`;
    }
}

@Singleton
@Events([Event.Type.UPDATED])
export class Plain {
    @Named("told")
    told(@Named("event") event: string): string {
        return event;
    }
}
''')
        Class<?> listener = context.classLoader.loadClass("app.Listener")
        Class<?> events = context.classLoader.loadClass("events.Events")
        def told = listener.getMethod("told", String)

        expect: "the annotations that Java keeps for the run time"
        !listener.isInterface()
        listener.getAnnotation(events).value()*.name() == ["INSERTED", "REMOVED"]
        listener.getAnnotation(Named).value() == "listener"
        told.getAnnotation(Named).value() == "told"
        told.parameters[0].getAnnotation(Named).value() == "event"
        listener.getMethod("created", String).getAnnotation(Named).value() == "created"
        listener.getMethod("text").getAnnotation(Named).value() == "JavaTypeNamed0x4142"

        and: "those that Java allows where they would be"
        listener.constructors.every { it.parameters.every { it.annotations.length == 0 } }

        and: "one bean, that runs in TypeScript"
        context.getBeansOfType(listener).size() == 1
        context.getBean(listener).told("insert") == "insert counted"
        listener.getMethod("created", String).invoke(null, "it") == "created it"

        and: "a class without the hint has none of them"
        def plain = context.classLoader.loadClass("app.Plain")
        plain.annotations.length == 0
        plain.getMethod("told", String).annotations.length == 0

        cleanup:
        context.close()
    }

    void "a class that has state or a method of its own stays a class, whatever it is marked"() {
        when:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { provided } from "micronaut";

@AllowsReflection
export abstract class Counting {
    private calls = 0;

    chat(message: string): string {
        return provided();
    }

    count(): number {
        return this.calls;
    }
}
''')

        then:
        !loader.loadClass("app.Counting").isInterface()
    }
}
