package io.micronaut.http.client.internal

import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.core.io.buffer.ByteBuffer
import io.micronaut.core.io.buffer.ReadBuffer
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.body.MessageBodyHandlerRegistry
import io.micronaut.http.client.ClientAttributes
import io.micronaut.http.simple.SimpleHttpHeaders
import io.micronaut.http.simple.SimpleHttpRequest
import io.micronaut.http.simple.SimpleHttpResponseFactory
import io.micronaut.http.HttpMethod
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.LocalDate

class AssumedContentTypeSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    void "the types that Accept '#accept' names are assumed"() {
        expect:
        AssumedContentType.of(request(true), request(true, accept), response()).mediaTypes()*.toString() == expected

        where:
        accept                                       | expected
        'application/json'                           | ['application/json']
        'application/xml;q=0.5, application/json'    | ['application/json', 'application/xml;q=0.5']
        '*/*'                                        | []
        'application/*, text/plain'                  | ['text/plain']
        'application/json;q=0'                       | []
        'application/json;q=0.0, application/xml'    | ['application/xml']
        null                                         | []
    }

    void "nothing is assumed for the low-level client"() {
        expect:
        AssumedContentType.of(request(false), request(false, 'application/json'), response()) == AssumedContentType.NONE
    }

    void "nothing is assumed for a response with a Content-Type"() {
        expect:
        AssumedContentType.of(request(true), request(true, 'application/json'), response().contentType('text/plain')) == AssumedContentType.NONE
    }

    void "a body is read as #type"() {
        expect:
        read(['application/json'], Argument.of(type), body).get() == expected

        where:
        type      | body            | expected
        Map       | '{"a":"b"}'     | [a: 'b']
        List      | '["a"]'         | ['a']
        LocalDate | '"2020-01-02"'  | LocalDate.of(2020, 1, 2)
    }

    void "a raw type #type is not read"() {
        expect:
        read(['application/json'], Argument.of(type), '"YQ=="').isEmpty()

        where:
        type << [Object, String, CharSequence, byte[], char[], ByteBuffer, ReadBuffer, java.nio.ByteBuffer, InputStream]
    }

    void "the types are tried in order"() {
        expect:
        read(['application/x-unknown', 'application/json'], Argument.of(Map), '{"a":"b"}').get() == [a: 'b']
    }

    void "a body that can't be read is left to the caller"() {
        expect:
        read(['application/json'], Argument.of(Map), body).isEmpty()

        where:
        body << ['OK', 'null']
    }

    void "a body with a Content-Type is not read"() {
        given:
        def headers = new SimpleHttpHeaders([(HttpHeaders.CONTENT_TYPE): 'text/plain'], context.conversionService)

        expect:
        read(['application/json'], Argument.of(Map), '{"a":"b"}', headers).isEmpty()
    }

    void "#type is a simple value: #simple"() {
        expect:
        AssumedContentType.isSimpleValue(type) == simple

        where:
        type       | simple
        int        | true
        Integer    | true
        LocalDate  | true
        HttpMethod | true
        List       | false
        Map        | false
    }

    private Optional<?> read(List<String> types, Argument<?> type, String body, HttpHeaders headers = new SimpleHttpHeaders(context.conversionService)) {
        new AssumedContentType(types.collect { MediaType.of(it) }).read(
            context.getBean(MessageBodyHandlerRegistry), type, headers,
            { ByteArrayBufferFactory.INSTANCE.wrap(body.getBytes(StandardCharsets.UTF_8)) })
    }

    private HttpRequest<?> request(boolean declarative, String accept = null) {
        def request = new SimpleHttpRequest<>(HttpMethod.GET, '/', null)
        if (declarative) {
            ClientAttributes.setInvocationContext(request, Stub(MethodInvocationContext))
        }
        if (accept != null) {
            request.header(HttpHeaders.ACCEPT, accept)
        }
        request
    }

    private static response() {
        new SimpleHttpResponseFactory().ok()
    }
}
