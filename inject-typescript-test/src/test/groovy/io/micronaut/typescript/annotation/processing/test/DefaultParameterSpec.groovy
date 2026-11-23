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
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.inject.BeanDefinition
import io.micronaut.runtime.server.EmbeddedServer

/**
 * Parameters with default values: Java may leave them out, and the default of TypeScript is used (BL134).
 */
class DefaultParameterSpec extends AbstractTypeScriptTypeElementSpec {

    void "Java leaves out a parameter that has a default"() {
        given:
        ApplicationContext context = buildContext('''\
import { Bean, Executable, Factory } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";

@Introspected
export class Point {
    x: int = 0;

    moved(by: int = 10): int {
        return this.x + by;
    }
}

@Singleton
export class Defaults {
    private injected = "nothing";

    @Inject
    use(made: Made = new Made("default"), other: Other = new Other("other")): void {
        this.injected = `${made.name} ${other.name}`;
    }

    read(): string {
        return this.injected;
    }

    @Executable
    numbers(a: int = 1, b: long = 2, c = 3.5, flag: boolean = true): string {
        return `${a} ${b} ${c} ${flag}`;
    }

    @Executable
    objects(point: Point = new Point(), names: string[] = ["a"], text: string | null = "t"): string {
        return `${point.x} ${names.join("+")} ${text}`;
    }

    @Executable
    middle(first: string, second: string = "second", third: string = first + "!"): string {
        return `${first} ${second} ${third}`;
    }

    @Executable
    some(separator: string = "-", ...parts: string[]): string {
        return parts.join(separator);
    }

    static twice(value: int = 4): int {
        return value * 2;
    }
}

export class Made {
    constructor(readonly name: string) {
    }
}

export class Other {
    constructor(readonly name: string) {
    }
}

@Factory
export class Others {
    @Bean
    other(made: Made = new Made("none")): Other {
        return new Other("made of " + made.name);
    }
}
''')
        def bean = getBean(context, "app.Defaults")
        BeanDefinition<?> definition = getBeanDefinition(context, "app.Defaults")
        Class<?> type = definition.beanType
        def point = context.classLoader.loadClass("app.Point").newInstance()

        expect: "the arguments are nullable, and those of primitives are objects"
        definition.executableMethods.find { it.methodName == "numbers" }.argumentTypes*.name == ["java.lang.Integer", "java.lang.Long", "java.lang.Double", "java.lang.Boolean"]
        definition.executableMethods.find { it.methodName == "numbers" }.arguments*.isNullable() == [true, true, true, true]
        !definition.executableMethods.find { it.methodName == "middle" }.arguments[0].isNullable()

        and: "null stands for an argument that is left out"
        bean.numbers(null, null, null, null) == "1 2 3.5 true"
        bean.numbers(5, 6L, 7d, false) == "5 6 7 false"
        bean.objects(null, null, null) == "0 a t"
        bean.objects(point, ["b", "c"], "x") == "0 b+c x"
        bean.middle("f", null, null) == "f second f!"
        bean.middle("f", null, "t") == "f second t"
        bean.some(null, ["a", "b"]) == "a-b"
        type.getMethod("twice", Integer).invoke(null, [null] as Object[]) == 8
        point.moved(null) == 10
        point.moved(2) == 2

        and: "a bean that is missing, of an injected method and of a method of a factory"
        bean.read() == "default made of none"

        cleanup:
        context.close()
    }

    void "a method with advice is called from TypeScript without what has a default"() {
        given:
        ApplicationContext context = buildContext('''\
import { Around } from "java:io.micronaut.aop";
import { InterceptorBean, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Object as JavaObject } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Around
class TracedMembers {
}
export const Traced = annotation(TracedMembers);

@Singleton
@InterceptorBean(Traced)
export class Tracer implements MethodInterceptor.Required<JavaObject, JavaObject> {
    intercept(context: MethodInvocationContext<JavaObject, JavaObject>): any {
        return context.proceed();
    }
}

@Singleton
export class Service {
    all(): string {
        return [this.one(), this.one(2), this.two("a"), this.two("a", 3), this.two("a", undefined, "z"), this.some(), this.some("+"), this.some("+", "a", "b"),
            this.maybe(), this.maybe(["x"])].join("|");
    }

    @Traced
    one(value: int = 1): int {
        return value;
    }

    @Traced
    two(text: string, times: int = 2, end: string = "."): string {
        return text.repeat(times) + end;
    }

    @Traced
    some(separator: string = "-", ...parts: string[]): string {
        return `<${parts.join(separator)}>`;
    }

    @Traced
    maybe(values?: string[]): int {
        return values ? values.length : -1;
    }
}
''')

        expect:
        getBean(context, "app.Service").all() == "1|2|aa.|aaa.|aaz|<>|<>|<a+b>|-1|1"

        cleanup:
        context.close()
    }

    void "a route has a parameter with a default, which a request may leave out"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Get, Header, Post, QueryValue } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

@Controller("/defaults")
export class DefaultsController {
    @Get("/list{?page,size}")
    list(page: int = 1, size: int = 20): string {
        return `${page} ${size}`;
    }

    @Get("/header")
    header(@Header("X-Name") name: string = "nobody", @QueryValue tags: string[] = ["none"]): string {
        return `${name} ${tags.join(",")}`;
    }

    @Get("/required")
    required(@QueryValue id: int, suffix: string = "!"): string {
        return id + suffix;
    }

    @Post("/form")
    form(name: string, count: int = 3): string {
        return `${name} ${count}`;
    }
}
''', ["micronaut.server.port": -1], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        expect:
        client.retrieve("/defaults/list") == "1 20"
        client.retrieve("/defaults/list?size=5") == "1 5"
        client.retrieve("/defaults/list?page=2&size=5") == "2 5"
        client.retrieve("/defaults/header") == "nobody none"
        client.retrieve("/defaults/header?tags=a&tags=b") == "nobody a,b"
        client.retrieve("/defaults/required?id=4") == "4!"
        client.retrieve(io.micronaut.http.HttpRequest.POST("/defaults/form", [name: "n"])) == "n 3"

        when:
        client.retrieve("/defaults/required")

        then:
        def e = thrown(HttpClientResponseException)
        e.status.code == 400

        cleanup:
        client.close()
        context.close()
    }

    void "an override keeps the types Java overrides with, and the default of the one that runs is used"() {
        given:
        java('''
package sized;

public interface Sized {
    int size(int by, String unit);
}
''')
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Sized } from "java:sized";
import type { int } from "micronaut";

export abstract class Base {
    scale(by: int): int {
        return by;
    }

    name(text: string = "base"): string {
        return text;
    }
}

@Singleton
export class Child extends Base implements Sized {
    override scale(by: int = 3): int {
        return by * 2;
    }

    override name(text: string = "child"): string {
        return text;
    }

    size(by: int = 7, unit: string = "cm"): int {
        return by + unit.length;
    }
}
''')
        def child = getBean(context, "app.Child")

        expect:
        child.scale(2) == 4
        child.name(null) == "child"
        child.size(1, null) == 3

        cleanup:
        context.close()
    }
}
