package io.micronaut.http.server.netty.binding

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import spock.lang.Issue
import spock.lang.Specification

class FormDataDiskSpec extends Specification {
    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/6705')
    void "test parsing form to map with disk attributes"() {
        given:
        def server = (EmbeddedServer) ApplicationContext.run(EmbeddedServer, [
                'micronaut.server.multipart.disk': true,
                'micronaut.server.multipart.mixed': true,
                'micronaut.server.thread-selection': 'IO',
                'netty.resource-leak-detector-level': 'paranoid'
        ])
        def client = server.applicationContext.createBean(HttpClient, server.URI)

        when:
        HttpResponse<?> response = Flux.from(client.exchange(HttpRequest.POST('/form-disk/object', [
                name:"Fred"
        ]).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), String)).blockFirst()

        then:
        response.status == HttpStatus.OK
        response.body.isPresent()
        response.body.get() == '{"name":"Fred"}'

        cleanup:
        server.stop()
        client.stop()
    }

    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/6705')
    void "test parsing form to map with mixed attributes"() {
        given:
        def server = (EmbeddedServer) ApplicationContext.run(EmbeddedServer, [
                'micronaut.server.multipart.mixed': true,
                'micronaut.server.thread-selection': 'IO',
                'netty.resource-leak-detector-level': 'paranoid'
        ])
        def client = server.applicationContext.createBean(HttpClient, server.URI)

        when:
        HttpResponse<?> response = Flux.from(client.exchange(HttpRequest.POST('/form-disk/object', [
                name:"Fred",
        ]).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), String)).blockFirst()

        then:
        response.status == HttpStatus.OK
        response.body.isPresent()
        response.body.get() == '{"name":"Fred"}'

        cleanup:
        server.stop()
        client.stop()
    }

    void "test url encoded form values that need decoding are decoded with #storage attributes"(String storage, Map<String, Object> config) {
        given:
        def server = (EmbeddedServer) ApplicationContext.run(EmbeddedServer, config + [
                'micronaut.server.thread-selection': 'IO',
                'netty.resource-leak-detector-level': 'paranoid'
        ])
        def client = server.applicationContext.createBean(HttpClient, server.URI)
        // bigger than the chunks in which netty decodes attributes that are on disk
        def large = 'Fred & Wilma = 100% Flintstone! ' * 1000

        when:
        HttpResponse<Map> response = Flux.from(client.exchange(HttpRequest.POST('/form-disk/object', [
                name: "Fred Flintstone!",
                age : "45",
                large: large,
        ]).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), Map)).blockFirst()

        then:
        response.status == HttpStatus.OK
        response.body().name == "Fred Flintstone!"
        response.body().age == "45"
        response.body().large == large

        cleanup:
        client.stop()
        server.stop()

        where:
        storage  | config
        'memory' | [:]
        'disk'   | ['micronaut.server.multipart.disk': true]
        'mixed'  | ['micronaut.server.multipart.mixed': true, 'micronaut.server.multipart.threshold': 4]
    }

    @Controller(value = '/form-disk', consumes = MediaType.APPLICATION_FORM_URLENCODED)
    static class FormController {
        @Post('/object')
        Object object(@Body Object object) {
            object
        }
    }
}
