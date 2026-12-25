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

import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper

class NativeImageMetadataSpec extends AbstractTypeScriptTypeElementSpec {

    void "the members of Java that the JavaScript names are registered, on the types that declare them"() {
        when:
        List<Map> reflection = metadata("nativeimage", '''
import { HttpRequest, HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Answer {
    constructor(readonly text: string) {
    }
}

@Controller("/native")
export class NativeController {
    @Get
    index(request: HttpRequest<unknown>): HttpResponse<Answer> {
        const agent = request.getHeaders().get("User-Agent") ?? "nobody";
        request.getHeaders().forEach((name: string, values: unknown) => console.log(name, values));
        return HttpResponse.status<Answer>(HttpStatus.ACCEPTED).contentType(new MediaType("text/plain")).body(new Answer(agent));
    }
}
''')

        then: "a Java type written for a TypeScript class has all its members"
        entry(reflection, "nativeimage.Answer") == [type: "nativeimage.Answer", allPublicConstructors: true, allPublicMethods: true, allPublicFields: true]
        entry(reflection, "nativeimage.NativeController").allPublicMethods
        !entry(reflection, "nativeimage.AnswerTargetTypeMapping")

        and: "a method is registered on the interface that declares it, and what it returns has the next one"
        methods(reflection, "io.micronaut.http.HttpMessage").contains("getHeaders()")
        methods(reflection, "io.micronaut.core.convert.value.ConvertibleMultiValues").contains("get(java.lang.CharSequence)")

        and: "a static method, a constant, and the constructors of a class the JavaScript has as a value"
        methods(reflection, "io.micronaut.http.HttpResponse").contains("status(io.micronaut.http.HttpStatus)")
        entry(reflection, "io.micronaut.http.HttpStatus").fields.contains([name: "ACCEPTED"])
        methods(reflection, "io.micronaut.http.MediaType").contains("<init>(java.lang.String)")
        methods(reflection, "io.micronaut.http.MutableHttpResponse").contains("contentType(io.micronaut.http.MediaType)")

        and: "a method the JavaScript does not name is not"
        !methods(reflection, "io.micronaut.http.HttpMessage").contains("getBody()")

        and: "an annotation is a type and nothing more, and a type of the run time is not registered"
        entry(reflection, "io.micronaut.http.annotation.Controller") == [type: "io.micronaut.http.annotation.Controller"]
        !entry(reflection, "io.micronaut.context.typescript.JsBean")

        and: "a functional interface that the JavaScript reaches, whose forEach it calls, is implemented by a proxy"
        reflection.any { it.type == [proxy: ["java.lang.Iterable"]] }

        and: "one that nothing the JavaScript reaches takes is not, nor one that describes a type, which the engine reads in the code it compiles as the application runs"
        !reflection.any { it.type == [proxy: ["io.micronaut.http.filter.FilterChain"]] }
        !reflection.any { it.type == [proxy: ["java.lang.reflect.GenericArrayType"]] }
    }

    void "a public method a public class has from a class that is not public is registered on the public class"() {
        given:
        java('''
package nativebase;

abstract class Base {
    public String greet() {
        return "hello";
    }

    public static String hidden() {
        return "static";
    }
}
''', '''
package nativebase;

public class Greeter extends Base {
}
''')

        when:
        List<Map> reflection = metadata("nativebridged", '''
import { Greeter } from "java:nativebase";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeting {
    text(greeter: Greeter): string {
        // the declarations of the Java API have no method of a class that is not public
        return (greeter as unknown as { greet(): string }).greet();
    }
}
''')

        then: "Java writes a bridge of the method into the public class, which is where the engine finds it"
        methods(reflection, "nativebase.Greeter").contains("greet()")
        !entry(reflection, "nativebase.Base")
    }

    void "a constant of an annotation is registered where the JavaScript reads it"() {
        when:
        List<Map> reflection = metadata("nativeconstant", '''
import { Singleton } from "java:jakarta.inject";
import { Numbered } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
@Numbered(Numbered.WRITTEN)
export class Reader {
    read(): number {
        return Numbered.READ;
    }
}
''')

        then:
        entry(reflection, "io.micronaut.typescript.annotation.processing.test.fixture.Numbered").fields == [[name: "READ"]]
    }

    void "the metadata of a build that names its group and module is kept under those names"() {
        given:
        processorOptions(["micronaut.processing.group": "com.example", "micronaut.processing.module": "shop"])

        when:
        Map<String, byte[]> output = buildOutput("nativenamed", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Named {
}
''')

        then:
        output.keySet().findAll { it.startsWith("META-INF/native-image/") } == ["META-INF/native-image/com.example/shop-typescript/reachability-metadata.json"] as Set
    }

    private List<Map> metadata(String packageName, String typeScript) {
        Map<String, byte[]> output = buildOutput(packageName, typeScript)
        List<String> files = output.keySet().findAll { it.startsWith("META-INF/native-image/io.micronaut.typescript/") && it.endsWith("/reachability-metadata.json") }.toList()
        assert files.size() == 1
        return JsonMapper.createDefault().readValue(output[files[0]], Argument.mapOf(String, Object)).reflection as List<Map>
    }

    private static Map entry(List<Map> reflection, String type) {
        return reflection.find { it.type == type }
    }

    private static List<String> methods(List<Map> reflection, String type) {
        Map found = entry(reflection, type)
        assert found != null: "no entry for " + type
        return (found.methods ?: []).collect { it.name + "(" + it.parameterTypes.join(", ") + ")" }
    }
}
