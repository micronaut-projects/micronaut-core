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
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.util.environment.RestoreSystemProperties

/**
 * The rules of routes and of declarative clients, which the build checks for a class written in TypeScript as it
 * does for a Java one.
 */
class RouteValidationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Body, Controller, Get, Header, PathVariable, Post, QueryValue, RequestBean } from "java:io.micronaut.http.annotation";
import type { PathVariables } from "java:io.micronaut.http";
import { Creator, Introspected } from "java:io.micronaut.core.annotation";
import { Optional } from "java:java.util";
import type { JavaOptional } from "micronaut";
'''

    private static String missing(String variable) {
        return "The route declares a uri variable named [$variable], but no corresponding method argument is present"
    }

    private static String optional(String variable) {
        return "The uri variable [$variable] is optional, but the corresponding method argument [java.lang.String $variable] is not defined as an Optional or annotated with a Nullable annotation."
    }

    // the errors of a controller whose body is given, and of what is declared after it
    private List<String> controller(String body, String after = "", String path = "/foo") {
        return buildErrors("app", IMPORTS + """
@Controller("$path")
export class Foo {
$body
}
""" + after)
    }

    void "a variable of the route needs a parameter"() {
        expect:
        controller('@Get("/{abc}") abc(abc: string): string { return ""; }') == []
        controller('@Get("/{abc}") abc(abc: string): string { return ""; }', "", '/${version}/foo') == []
        controller('@Get("/{abc}") abc(@QueryValue("abc") def: string): string { return ""; }') == []
        controller('@Get("/{name}") abc(@Header("pet-name") name: string, @QueryValue("name") pathName: string): string { return ""; }') == []
        controller('@Get("/{abc}/{def}") abc(pathVariables: PathVariables): string { return ""; }') == []
        controller('@Get("/{abc}") async abc(abc: string): Promise<string> { return ""; }') == []
        controller('@Get("/{abc}") async *abc(abc: string): AsyncIterable<string> { yield abc; }') == []

        and:
        controller('@Get("/{abc}") abc(): string { return ""; }').any { it.contains(missing("abc")) }
        controller('@Get("/{abc}") async abc(): Promise<string> { return ""; }').any { it.contains(missing("abc")) }
        controller('@Get("/{abc}") async *abc(): AsyncIterable<string> { yield ""; }').any { it.contains(missing("abc")) }
    }

    void "the properties of a body are parameters of the route"() {
        expect:
        controller('@Post("/{abc}") abc(@Body book: Book): string { return ""; }', '''
@Introspected
export class Book {
    abc = "";
}
''') == []
        controller('@Post("/{abc}") abc(@Body book: Shape): string { return ""; }', 'export interface Shape { abc: string; }') == []
        controller('@Post("/{def}") abc(@Body book: Shape): string { return ""; }', 'export interface Shape { abc: string; }').any { it.contains(missing("def")) }
    }

    void "every variable of several routes needs a parameter"() {
        expect:
        controller('@Get({ uris: ["/{abc}"] }) abc(abc: string): string { return ""; }') == []
        controller('@Get({ uris: ["/{abc}", "/{def}"] }) abc(abc: string | null, def?: string): string { return ""; }') == []
        controller('@Get({ uris: ["/{abc}", "/{def}"] }) abc(abc: string): string { return ""; }').any { it.contains(missing("def")) }
    }

    void "the properties of a request bean are parameters of the route"() {
        expect: "a class with fields"
        controller('@Get("/{abc}") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @QueryValue("abc")
    def: string = "";
}
''') == []

        and: "a class with a constructor"
        controller('@Get("/{abc}/{def}") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    constructor(readonly pathVariables: PathVariables) {
    }
}
''') == []

        and:
        controller('@Get("/{abc}") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
}
''').any { it.contains(missing("abc")) }
        controller('@Get({ uris: ["/{abc}", "/{def}"] }) abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @PathVariable
    abc: string = "";
}
''').any { it.contains(missing("def")) }
        controller('@Get({ uris: ["/{abc}", "/{def}"] }) abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @PathVariable
    abc: string | null = null;

    @PathVariable
    def?: string;
}
''') == []
    }

    @RestoreSystemProperties
    void "the rules can be switched off"() {
        given:
        System.setProperty("micronaut.route.validation", "false")

        expect:
        controller('@Get("/{abc}") abc(): string { return ""; }') == []
    }

    void "a variable that is optional needs a parameter that may be absent"() {
        expect: "a type that includes null or undefined, a question mark, an Optional and a default"
        controller('@Get("{/abc}") abc(abc: string | null): string { return ""; }') == []
        controller('@Get("{/abc}") abc(abc: string | undefined): string { return ""; }') == []
        controller('@Get("{/abc}") abc(abc?: string): string { return ""; }') == []
        controller('@Get("{/abc}") abc(abc: JavaOptional<string>): string { return ""; }') == []
        controller('@Get("{/abc}") abc(@PathVariable({ defaultValue: "x" }) abc: string): string { return ""; }') == []
        controller('@Get("/{abc}") abc(abc: string): string { return ""; }') == []

        and:
        controller('@Get("{/abc}") abc(abc: string): string { return ""; }').any { it.contains(optional("abc")) }
        controller('@Get("/{?abc}") abc(abc: string): string { return ""; }').any { it.contains(optional("abc")) }
        controller('@Get("/{&abc}") abc(abc: string): string { return ""; }').any { it.contains(optional("abc")) }
    }

    void "a variable that not every route of a method has is optional: #uris"() {
        expect:
        controller("@Get({ uris: $uris }) abc($parameters): string { return \"\"; }").any { it.contains(optional("abc")) } == refused

        where:
        uris                  | parameters                    || refused
        '["/{?abc}"]'         | 'abc: string | null'          || false
        '["/{abc}", "/{?def}"]' | 'abc: string, def: string | null' || true
        '["/{abc}", "/{?abc}"]' | 'abc: string'               || true
        '["/{abc}", "/{abc}"]'  | 'abc: string'               || false
        '["/{?abc}", "/{?abc}"]' | 'abc?: string'             || false
        '["/{?abc}", "/{abc}"]' | 'abc: string'               || true
        '["/{abc}", "/{def}"]'  | 'abc: string, def: string'  || true
    }

    void "a property of a request bean for an optional variable may be absent: #declaration"() {
        expect:
        controller("@Get($route) abc(@RequestBean bean: Bean): string { return \"\"; }", """
@Introspected
export class Bean {
    $declaration
}
""").any { it.contains(optional("abc")) } == refused

        where:
        route                                | declaration                                                                            || refused
        '"{/abc}"'                           | '@PathVariable abc: string | null = null;'                                              || false
        '"{/abc}"'                           | '@PathVariable abc: JavaOptional<string> = Optional.empty();'                           || false
        '"{/abc}"'                           | '@PathVariable({ defaultValue: "x" }) abc: string = "";'                                || false
        '"{/abc}"'                           | '@PathVariable abc: string = "";'                                                       || true
        '"/{?abc}"'                          | '@QueryValue abc?: string;'                                                             || false
        '"/{?abc}"'                          | '@QueryValue abc: string = "";'                                                         || true
        '"/{&abc}"'                          | '@PathVariable abc: string = "";'                                                       || true
        '{ uris: ["/{abc}", "/{?def}"] }'    | '@PathVariable abc: string = ""; @PathVariable def: string | null = null;'              || true
        '{ uris: ["/{?abc}", "/{abc}"] }'    | '@PathVariable abc: string = "";'                                                       || true
        '{ uris: ["/{?abc}", "/{?abc}"] }'   | '@PathVariable abc: string | null = null;'                                              || false
        '{ uris: ["/{abc}", "/{abc}"] }'     | '@PathVariable abc: string = "";'                                                       || false
    }

    void "a request bean is created by its constructor or written to its fields: #bean"() {
        expect:
        controller('@Get("/abc") abc(@RequestBean bean: Bean): string { return ""; }', "@Introspected\nexport class Bean {\n$bean\n}") == []

        where:
        bean << [
            'constructor(@QueryValue readonly abc: string | null) { }',
            'constructor(@QueryValue readonly abc: string | null, @QueryValue readonly def: string | null) { }',
            '@QueryValue readonly abc: string | null; constructor(abc: string | null) { this.abc = abc; }',
            'constructor(abc: string | null); constructor(abc: string | null, def: string | null); constructor(@QueryValue readonly abc: string | null, @QueryValue readonly def: string | null = null) { }',
            '@QueryValue abc: string | null = null; @Creator static of(abc: string | null): Bean { const bean = new Bean(); bean.abc = abc; return bean; }',
            '@QueryValue abc: string | null = null;',
            'constructor(@QueryValue readonly abc: string | null) { } isCheckEquality(): boolean { return true; }',
            'constructor(@QueryValue readonly abc: string | null) { } get checkEquality(): boolean { return true; }'
        ]
    }

    void "a property of a request bean that nothing sets is refused"() {
        expect: "one that is readonly and no property of the constructor"
        controller('@Get("/abc") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @QueryValue
    readonly abc: string | null = null;
}
''').any { it.contains("Bindable property [abc] for type [app.Bean] is Read only and cannot be set during initialization.") }

        and: "one the constructor leaves out"
        controller('@Get("/abc") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @QueryValue
    readonly abc: string | null = null;

    constructor(@QueryValue readonly def: string | null) {
    }
}
''').any {
            it.contains("Primary Constructor or @Creator Method for Bindable property [abc] for type [app.Bean] found, but there is no constructor/method parameter with name equal to [abc].")
        }
    }

    void "a decorator on a parameter that is no property is refused"() {
        expect:
        controller('@Get("/abc") abc(@RequestBean bean: Bean): string { return ""; }', '''
@Introspected
export class Bean {
    @QueryValue
    readonly abc: string | null;

    constructor(@QueryValue abc: string | null) {
        this.abc = abc;
    }
}
''').any { it.contains("Parameter of Primary Constructor (or @Creator Method) [abc] for type [app.Bean] has one of @Bindable annotations. This is not supported.") }
    }

    void "a route a class inherits is checked"() {
        expect: "where the base class is abstract, and the route is in a class the controller extends"
        buildErrors("app", IMPORTS + '''
export abstract class Base {
    @Get("/{abc}")
    find(abc: string): string {
        return abc;
    }
}

@Controller("/foo")
export class Foo extends Base {
}
''') == []
        buildErrors("app", IMPORTS + '''
export abstract class Base {
    @Get("/{abc}")
    find(): string {
        return "";
    }
}

@Controller("/foo")
export class Foo extends Base {
}
''').any { it.contains(missing("abc")) }
    }

    void "a declarative client does not name types of the server"() {
        given:
        String imports = '''
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { StreamedFile } from "java:io.micronaut.http.server.types.files";
import type { InputStream } from "java:java.io";
import type { MediaType } from "java:io.micronaut.http";
import { provided } from "micronaut";
'''
        def client = { String method, String before = "" ->
            buildErrors("app", imports + before + """
@Client("/foo")
export abstract class Foo {
    @Get
    $method {
        return provided();
    }
}
""")
        }

        expect:
        client("abc(): string") == []
        client("async abc(): Promise<string>") == []
        client("abc(): StreamedFile").any {
            it.contains("The type [io.micronaut.http.server.types.files.StreamedFile] must not be used in declarative client methods. The type is specific to server based usages.")
        }
        client("abc(): InheritedStreamedFile", '''
export class InheritedStreamedFile extends StreamedFile {
    constructor(inputStream: InputStream, mediaType: MediaType) {
        super(inputStream, mediaType);
    }
}
''').any { it.contains("The type [app.InheritedStreamedFile] must not be used in declarative client methods. The type is specific to server based usages.") }
        client("abc(file: StreamedFile): string").any {
            it.contains("The type [io.micronaut.http.server.types.files.StreamedFile] must not be used in declarative client methods. The type is specific to server based usages.")
        }
    }

    void "an inherited route answers requests"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export abstract class Base {
    @Get({ value: "/inherited/{abc}", produces: "text/plain" })
    find(abc: string): string {
        return this.describe(abc);
    }

    @Get({ value: "/later/{abc}", produces: "text/plain" })
    async later(abc: string): Promise<string> {
        return this.describe(abc);
    }

    abstract describe(abc: string): string;
}

@Controller("/foo")
export class Foo extends Base {
    describe(abc: string): string {
        return `foo ${abc}`;
    }
}
''', ["micronaut.server.port": -1], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL).toBlocking()

        expect:
        client.retrieve("/foo/inherited/x") == "foo x"
        client.retrieve("/foo/later/y") == "foo y"

        cleanup:
        context?.close()
    }
}
