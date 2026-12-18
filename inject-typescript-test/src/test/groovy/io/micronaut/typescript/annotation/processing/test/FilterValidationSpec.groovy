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

/**
 * The rules of filter methods and of the methods of a WebSocket, which the build checks for a class written in
 * TypeScript as it does for a Java one. That such classes run is what TraceFilterSpec, AsyncTest and
 * SimpleTextWebSocketSpec of the guide show.
 */
class FilterValidationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Body, ClientFilter, Part, RequestFilter, ResponseFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { PreMatching } from "java:io.micronaut.http.server.annotation";
import type { HttpRequest, HttpResponse, MutableHttpResponse, PathVariables } from "java:io.micronaut.http";
import type { FilterContinuation } from "java:io.micronaut.http.filter";
import type { AsyncRequestBody } from "java:io.micronaut.http.body";
import type { FileUpload, FormData, FormPart, FormParts } from "java:io.micronaut.http.form";
import type { CompletedAttribute, CompletedFileUpload, CompletedPart, PartData, StreamingFileUpload } from "java:io.micronaut.http.multipart";
import type { ByteBuffer } from "java:io.micronaut.core.io.buffer";
import type { CharSequence } from "java:java.lang";
import type { CompletableFuture, CompletionStage } from "java:java.util.concurrent";
import { OnMessage, OnOpen, ServerWebSocket, ClientWebSocket } from "java:io.micronaut.websocket.annotation";
import type { WebSocketPongMessage, WebSocketSession } from "java:io.micronaut.websocket";
import type { bytes, int, JavaOptional } from "micronaut";
'''

    // the errors of a filter whose methods are given
    private List<String> filter(String methods, String kind = "ServerFilter", String after = "", String typeParameters = "") {
        return buildErrors("app", IMPORTS + """
@$kind()
export class Foo$typeParameters {
$methods
}
""" + after)
    }

    private List<String> socket(String methods, String kind = '@ServerWebSocket("/chat/{topic}")\nexport class') {
        return buildErrors("app", IMPORTS + """
$kind ChatSocket {
$methods
}
""")
    }

    void "a type a filter method cannot have is refused"() {
        expect:
        filter("@RequestFilter test(foo: string): void { }").any { it.contains("Unsupported filter method parameter type: java.lang.String") }
        filter('@RequestFilter test(): string { return ""; }').any { it.contains("Unsupported filter return type: java.lang.String") }
        filter('@RequestFilter async test(): Promise<string> { return ""; }').any { it.contains("Unsupported filter return type: java.lang.String") }
        filter("@RequestFilter test(response: HttpResponse<any>): void { }").any { it.contains("Filter is called before the response is known, can't have a response argument") }
    }

    void "what a response filter returns is a response"() {
        expect:
        filter("@ResponseFilter test(): AsyncIterable<HttpRequest<any>> { return null!; }").any { it.contains("Unsupported filter return type: io.micronaut.http.HttpRequest") }
        filter("@ResponseFilter test(): Promise<HttpRequest<any>> { return null!; }").any { it.contains("Unsupported filter return type: io.micronaut.http.HttpRequest") }
        filter("@ResponseFilter test(response: HttpResponse<any>): Promise<MutableHttpResponse<any>> { return null!; }") == []
    }

    void "a request filter method takes a continuation and returns a promise of a request or a response"() {
        expect:
        filter("""
    @RequestFilter
    blocking(request: HttpRequest<any>, continuation: FilterContinuation<HttpResponse<any>>): void {
    }

    @RequestFilter
    async stage(request: HttpRequest<any>, continuation: FilterContinuation<CompletionStage<HttpResponse<any>>>): Promise<HttpResponse<any>> {
        return await continuation.proceed();
    }

    @RequestFilter
    future(request: HttpRequest<any>, continuation: FilterContinuation<CompletableFuture<HttpResponse<any>>>): CompletableFuture<HttpResponse<any>> {
        return continuation.proceed();
    }

    @RequestFilter
    reactive(request: HttpRequest<any>, continuation: FilterContinuation<AsyncIterable<HttpResponse<any>>>): void {
    }

    @RequestFilter
    async other(request: HttpRequest<any>): Promise<HttpRequest<any>> {
        return request;
    }

    @RequestFilter
    async refused(request: HttpRequest<any>): Promise<HttpResponse<any> | null> {
        return null;
    }
""") == []
    }

    void "a method that returns nothing cannot have a continuation of #type"() {
        expect:
        filter("""
    @RequestFilter
    test(request: HttpRequest<any>, continuation: FilterContinuation<$type<HttpResponse<any>>>): void {
        continuation.proceed();
    }
""").any { it.contains("A filter method with a FilterContinuation<$type<HttpResponse<?>>> must return the response") }

        where:
        type << ["CompletionStage", "CompletableFuture"]
    }

    void "a continuation of another type is refused"() {
        given: "a Java type: a stage TypeScript declares is a Promise"
        java('''
package beside;

public class MyFuture<T> extends java.util.concurrent.CompletableFuture<T> {
}
''')

        expect:
        buildErrors("app", IMPORTS + '''
import type { MyFuture } from "java:beside";

@ServerFilter()
export class Foo {
    @RequestFilter
    test(request: HttpRequest<any>, continuation: FilterContinuation<MyFuture<HttpResponse<any>>>): Promise<HttpResponse<any>> {
        return null!;
    }
}
''').any { it.contains("Unsupported continuation type: beside.MyFuture, declare it as CompletionStage or CompletableFuture") }
    }

    void "a body is of a type the binder fills: #type"() {
        expect:
        filter("@RequestFilter test(@Body body: $type): void { }").any {
            it.contains("The @Body to a filter method can only be a raw type (byte[], String, ByteBuffer etc.)")
        } == refused

        where:
        type                  || refused
        "bytes"               || false
        "string"              || false
        "CharSequence"        || false
        "any"                 || false
        "ByteBuffer<any>"     || false
        "Map<string, any>"    || true
        "int[]"               || true
    }

    void "a body of a type variable is of the type of its bound"() {
        expect:
        filter("@RequestFilter test(@Body body: B): void { }", "ServerFilter", "", "<B extends CharSequence>") == []
    }

    void "a request filter of the server reads the body and the form"() {
        expect:
        filter("""
    @RequestFilter("/data")
    data(request: HttpRequest<any>, form: FormData, @Part("name") name: string, @Part("avatar") avatar: FileUpload, docs: FileUpload[], cover: JavaOptional<FileUpload>): void {
    }

    @RequestFilter("/parts")
    parts(parts: FormParts): void {
    }

    @RequestFilter("/part")
    part(part: FormPart): void {
    }

    @RequestFilter("/body")
    body(body: AsyncRequestBody): void {
    }
""") == []
        filter("@ResponseFilter test(response: HttpResponse<any>, form: FormData): void { }").any { it.contains("can only be bound in a request filter method of a @ServerFilter") }
        filter('@RequestFilter test(request: HttpRequest<any>, @Part("name") name: string): void { }', "ClientFilter").any {
            it.contains("@Part can only be bound in a request filter method of a @ServerFilter")
        }
    }

    void "a part that is read with the route cannot be bound: #type"() {
        expect:
        filter("@RequestFilter test(request: HttpRequest<any>, @Part(\"file\") file: $type): void { }").any {
            it.contains("cannot be bound in a filter method") && it.contains("use io.micronaut.http.form.FileUpload, io.micronaut.http.form.FormPart or io.micronaut.http.form.FormData")
        } == refused

        where:
        type                                || refused
        "CompletedFileUpload"               || true
        "StreamingFileUpload"               || true
        "CompletedPart"                     || true
        "CompletedAttribute"                || true
        "PartData"                          || true
        "AsyncIterable<CompletedFileUpload>" || true
        "AsyncIterable<PartData>"           || true
        "AsyncIterable<string>"             || true
        "AsyncIterable<AsyncIterable<bytes>>" || true
        "CompletedFileUpload[]"             || true
        "JavaOptional<CompletedFileUpload>" || true
        "string"                            || false
        "int"                               || false
        "int | null"                        || false
        "string[]"                          || false
        "JavaOptional<string>"              || false
        "FileUpload"                        || false
        "FileUpload[]"                      || false
        "JavaOptional<FileUpload>"          || false
        "FormPart"                          || false
    }

    void "the path variables are bound once the request is routed"() {
        expect:
        filter("""
    @RequestFilter("/items/{id}")
    request(request: HttpRequest<any>, pathVariables: PathVariables): void {
    }

    @ResponseFilter("/items/{id}")
    response(response: HttpResponse<any>, pathVariables: PathVariables): void {
    }
""") == []
        filter("@PreMatching @RequestFilter test(request: HttpRequest<any>, pathVariables: PathVariables): void { }").any {
            it.contains("A @PreMatching filter method runs before the request is routed and cannot bind the path variables of the route (io.micronaut.http.PathVariables)")
        }
        filter("@RequestFilter test(request: HttpRequest<any>, pathVariables: PathVariables): void { }", "ClientFilter").any {
            it.contains("can only be bound in a filter method of a @ServerFilter")
        }
    }

    void "a message handler has one message argument"() {
        expect:
        socket("@OnMessage onMessage(topic: string, message: string, session: WebSocketSession): void { }") == []
        socket("@OnMessage async onMessage(topic: string, message: string, session: WebSocketSession): Promise<string> { return message; }") == []
        socket("""
    @OnMessage
    onMessage(message: string): void {
    }

    @OnMessage
    onPong(pong: WebSocketPongMessage, session: WebSocketSession): void {
    }
""", '@ServerWebSocket("/chat")\nexport class') == []

        and:
        socket("@OnMessage onMessage(message: string, other: string): void { }", '@ServerWebSocket("/chat")\nexport class').any {
            it.contains("WebSocket @OnMessage handler has multiple possible message body arguments")
        }
        socket("@OnMessage onPong(pong: WebSocketPongMessage, message: string): void { }", '@ServerWebSocket("/chat")\nexport class').any {
            it.contains("WebSocket @OnMessage handler has multiple possible message body arguments")
        }
        socket("@OnMessage onMessage(topic: string, session: WebSocketSession): void { }").any {
            it.contains("WebSocket @OnMessage handler must define a message body argument")
        }
        socket("@OnMessage onMessage(): void { }", '@ClientWebSocket("/chat")\nexport abstract class').any {
            it.contains("WebSocket @OnMessage handler must define a message body argument")
        }
    }

    void "a handler of an opened WebSocket takes the variables of the route, the session and the request"() {
        expect:
        socket("@OnOpen onOpen(topic: string, username: string, session: WebSocketSession, request: HttpRequest<any>): void { }",
            '@ClientWebSocket("/chat/{topic}/{username}")\nexport abstract class') == []
        socket("@OnOpen onOpen(topic: string, other: string): void { }").any { it.contains("Parameter to @OnOpen must either be a URI variable, a WebSocketSession") }
    }
}
