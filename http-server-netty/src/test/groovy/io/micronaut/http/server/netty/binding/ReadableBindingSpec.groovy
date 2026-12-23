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
package io.micronaut.http.server.netty.binding

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.format.Format
import io.micronaut.core.io.Readable
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.CookieValue
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.Part
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Produces
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.annotation.RequestAttribute
import io.micronaut.http.annotation.RequestBean
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.cookie.Cookie
import io.micronaut.http.form.FormData
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.ServerWebSocket
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.net.http.WebSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

class ReadableBindingSpec extends Specification {

    static final String RESOURCE = "classpath:logback.xml"

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ReadableBindingSpec'])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "a Readable is not bound from #description"() {
        when:
        client.toBlocking().retrieve(request)

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
        e.response.getBody(String).get().contains("a Readable can only be the content of the body or of a part")

        where:
        description                       | request
        "a query value"                   | HttpRequest.GET("/readable-binding/query?p=$RESOURCE")
        "a list of query values"          | HttpRequest.GET("/readable-binding/list?p=$RESOURCE")
        "an optional query value"         | HttpRequest.GET("/readable-binding/optional?p=$RESOURCE")
        "an unannotated query value"      | HttpRequest.GET("/readable-binding/unannotated?p=$RESOURCE")
        "a property of a query bean"      | HttpRequest.GET("/readable-binding/pojo?p=$RESOURCE")
        "a formatted query bean"          | HttpRequest.GET("/readable-binding/pojo-format?bean=p,$RESOURCE")
        "a formatted bean with a setter"  | HttpRequest.GET("/readable-binding/setter-format?bean=p,$RESOURCE")
        "a header"                        | HttpRequest.GET("/readable-binding/header").header("X-P", RESOURCE)
        "a cookie"                        | HttpRequest.GET("/readable-binding/cookie").cookie(Cookie.of("p", RESOURCE))
        "a path variable"                 | HttpRequest.GET("/readable-binding/path/$RESOURCE")
        "a renamed path variable"         | HttpRequest.GET("/readable-binding/path-renamed/$RESOURCE")
        "an unannotated path variable"    | HttpRequest.GET("/readable-binding/path-unannotated/$RESOURCE")
        "a property of a request bean"    | HttpRequest.GET("/readable-binding/bean?p=$RESOURCE")
        "several parts"                   | multipart("/part-list", MultipartBody.builder().addPart("p", RESOURCE))
    }

    void "a request attribute that is a Readable is bound"() {
        expect:
        client.toBlocking().retrieve("/readable-binding/attribute") == "from the filter"
    }

    void "a part is bound to its content: #description"() {
        expect:
        client.toBlocking().retrieve(request) == RESOURCE

        where:
        description         | request
        "attribute"         | multipart("/part", MultipartBody.builder().addPart("p", RESOURCE))
        "text file"         | multipart("/part", file(MediaType.TEXT_PLAIN_TYPE))
        "JSON file"         | multipart("/part", file(MediaType.APPLICATION_JSON_TYPE))
        "binary file"       | multipart("/part", file(MediaType.APPLICATION_OCTET_STREAM_TYPE))
        "optional"          | multipart("/part-optional", MultipartBody.builder().addPart("p", RESOURCE))
        "optional file"     | multipart("/part-optional", file(MediaType.TEXT_PLAIN_TYPE))
        "form field"        | HttpRequest.POST("/readable-binding/part-form", [p: RESOURCE]).contentType(MediaType.APPLICATION_FORM_URLENCODED)
    }

    void "an exploded query bean does not open the resource"() {
        when:
        client.toBlocking().retrieve("/readable-binding/pojo-exploded?p=$RESOURCE")

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
    }

    void "a part keeps its bytes and its charset: #path"() {
        given: "a part with a charset of its own"
        String body = "--b\r\nContent-Disposition: form-data; name=\"p\"\r\nContent-Type: text/plain; charset=$charset\r\n\r\n\u00e9\r\n--b--\r\n"

        expect:
        client.toBlocking().retrieve(HttpRequest.POST("/readable-binding" + path, body.getBytes(StandardCharsets.ISO_8859_1))
            .contentType(MediaType.of("multipart/form-data; boundary=b"))) == expected

        where:
        path              | charset      || expected
        "/part-bytes"     | "ISO-8859-1" || "[-23] \u00e9"
        "/part-with-form" | "ISO-8859-1" || "[-23] \u00e9"
        "/part-bytes"     | "unknown"    || "[-23] \ufffd"
    }

    void "a part can be read more than once"() {
        expect:
        client.toBlocking().retrieve(multipart("/part-twice", file(MediaType.TEXT_PLAIN_TYPE))) == RESOURCE + RESOURCE
    }

    void "the body is bound to its content"() {
        expect:
        client.toBlocking().retrieve(HttpRequest.POST("/readable-binding/body", RESOURCE).contentType(MediaType.TEXT_PLAIN)) == RESOURCE
    }

    void "a part stored on disk is bound to its content"() {
        given:
        EmbeddedServer diskServer = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                    : 'ReadableBindingSpec',
            'micronaut.server.multipart.disk': true
        ])
        HttpClient diskClient = diskServer.applicationContext.createBean(HttpClient, diskServer.URL)

        expect:
        diskClient.toBlocking().retrieve(multipart("/part", file(MediaType.TEXT_PLAIN_TYPE))) == RESOURCE

        cleanup:
        diskClient.close()
        diskServer.close()
    }

    void "a WebSocket message is bound to its content"() {
        given:
        def answer = new CompletableFuture<String>()
        def listener = new WebSocket.Listener() {
            @Override
            CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                answer.complete(data.toString())
                return null
            }

            @Override
            void onError(WebSocket webSocket, Throwable error) {
                answer.completeExceptionally(error)
            }
        }
        def socket = java.net.http.HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://localhost:${server.port}/readable-binding-ws"), listener).get(10, TimeUnit.SECONDS)

        when:
        socket.sendText(RESOURCE, true)

        then:
        answer.get(10, TimeUnit.SECONDS) == RESOURCE

        cleanup:
        socket.abort()
    }

    private static HttpRequest<?> multipart(String path, MultipartBody.Builder body) {
        HttpRequest.POST("/readable-binding" + path, body.build()).contentType(MediaType.MULTIPART_FORM_DATA)
    }

    private static MultipartBody.Builder file(MediaType type) {
        MultipartBody.builder().addPart("p", "x", type, RESOURCE.getBytes(StandardCharsets.UTF_8))
    }

    @Requires(property = "spec.name", value = "ReadableBindingSpec")
    @Controller("/readable-binding")
    @Produces(MediaType.TEXT_PLAIN)
    @ExecuteOn(TaskExecutors.BLOCKING)
    static class ReadableController {

        @Get("/query")
        String query(@QueryValue Readable p) { p.asReader().text }

        @Get("/list")
        String list(@QueryValue List<Readable> p) { p[0].asReader().text }

        @Get("/optional")
        String optional(@QueryValue Optional<Readable> p) { p.get().asReader().text }

        @Get("/unannotated")
        String unannotated(Readable p) { p.asReader().text }

        @Get("/pojo")
        String pojo(@QueryValue QueryBean bean) { bean.p().asReader().text }

        @Get("/pojo-format")
        String pojoFormat(@QueryValue @Format("csv") QueryBean bean) { bean.p().asReader().text }

        @Get("/setter-format")
        String setterFormat(@QueryValue @Format("csv") SetterBean bean) { bean.p.asReader().text }

        @Get("/pojo-exploded{?bean*}")
        String pojoExploded(@QueryValue QueryBean bean) { bean.p().asReader().text }

        @Get("/header")
        String header(@Header("X-P") Readable p) { p.asReader().text }

        @Get("/cookie")
        String cookie(@CookieValue("p") Readable p) { p.asReader().text }

        @Get("/path/{p}")
        String path(@PathVariable Readable p) { p.asReader().text }

        @Get("/path-renamed/{q}")
        String pathRenamed(@PathVariable("q") Readable p) { p.asReader().text }

        @Get("/path-unannotated/{p}")
        String pathUnannotated(Readable p) { p.asReader().text }

        @Get("/bean")
        String bean(@RequestBean Bean bean) { bean.p.asReader().text }

        @Get("/attribute")
        String attribute(@RequestAttribute("readable") Readable p) { p.asReader().text }

        @Post("/part")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String part(@Part("p") Readable p) { p.asReader().text }

        @Post("/part-bytes")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        @Produces("text/plain;charset=UTF-8")
        String partBytes(@Part("p") Readable p) { p.asInputStream().bytes.toString() + " " + p.asReader().text }

        @Post("/part-with-form")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        @Produces("text/plain;charset=UTF-8")
        String partWithForm(FormData form, @Part("p") Readable p) { p.asInputStream().bytes.toString() + " " + p.asReader().text }

        @Post("/part-twice")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String partTwice(@Part("p") Readable p) { p.asReader().text + p.asReader().text }

        @Post("/part-optional")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String partOptional(@Part("p") Optional<Readable> p) { p.get().asReader().text }

        @Post("/part-list")
        @Consumes(MediaType.MULTIPART_FORM_DATA)
        String partList(@Part("p") List<Readable> p) { p[0].asReader().text }

        @Post("/part-form")
        @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
        String partForm(@Part("p") Readable p) { p.asReader().text }

        @Post("/body")
        @Consumes(MediaType.TEXT_PLAIN)
        String body(@Body Readable p) { p.asReader().text }
    }

    @Requires(property = "spec.name", value = "ReadableBindingSpec")
    @ServerFilter("/readable-binding/attribute")
    static class AttributeFilter {

        @RequestFilter
        void filter(HttpRequest<?> request) {
            request.setAttribute("readable", new Readable() {
                @Override
                InputStream asInputStream() { new ByteArrayInputStream("from the filter".bytes) }

                @Override
                boolean exists() { true }

                @Override
                String getName() { "attribute" }
            })
        }
    }

    @Requires(property = "spec.name", value = "ReadableBindingSpec")
    @ServerWebSocket("/readable-binding-ws")
    static class ReadableSocket {

        @OnMessage
        void onMessage(Readable message, WebSocketSession session) { session.sendAsync(message.asReader().text) }
    }

    @Introspected
    static class Bean {
        @QueryValue
        Readable p
    }

    @Introspected
    static class SetterBean {
        Readable p
    }

    @Introspected
    static record QueryBean(Readable p) {
    }
}
