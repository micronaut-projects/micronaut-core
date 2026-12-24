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
