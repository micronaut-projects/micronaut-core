package io.micronaut.http.client.jdk

import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class JdkNoContentTypeSpec extends Specification {

    @Shared
    @AutoCleanup('stop')
    Upstream upstream = new Upstream()

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(['spec.name': 'JdkNoContentTypeSpec', 'upstream.url': upstream.url])

    @Shared
    PetClient client = context.getBean(PetClient)

    void "a body without a Content-Type is read as the accepted type"() {
        expect:
        client.pet().name == 'Fred'
        client.pets()*.name == ['Fred']
        client.number() == 42
        client.letter() == Letter.A
    }

    void "a raw type is not decoded"() {
        expect:
        client.letterText() == '"A"'
    }

    void "a body of another type is not read"() {
        when:
        HttpResponse<Pet> response = client.text()

        then:
        response.body() == null
        response.getBody(String).get() == 'OK'
        client.textLetter().body() == null
    }

    void "the body of an error is read as the accepted type"() {
        when:
        client.error()

        then:
        HttpClientResponseException e = thrown()
        e.response.getBody(Pet).get().name == 'Fred'
    }

    @Introspected
    static class Pet {
        String name
    }

    static enum Letter { A }

    @Requires(property = 'spec.name', value = 'JdkNoContentTypeSpec')
    @Client('${upstream.url}')
    static interface PetClient {
        @Get('/pet')
        Pet pet()

        @Get('/pets')
        List<Pet> pets()

        @Get('/number')
        Integer number()

        @Get('/letter')
        Letter letter()

        @Get('/letter')
        String letterText()

        @Get('/text')
        HttpResponse<Pet> text()

        @Get('/text')
        HttpResponse<Letter> textLetter()

        @Get('/error')
        Pet error()
    }

    static class Upstream {
        private final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)

        Upstream() {
            respond('/pet', 200, '{"name":"Fred"}')
            respond('/pets', 200, '[{"name":"Fred"}]')
            respond('/number', 200, '42')
            respond('/letter', 200, '"A"')
            respond('/text', 200, 'OK')
            respond('/error', 400, '{"name":"Fred"}')
            server.start()
        }

        String getUrl() {
            "http://localhost:${server.address.port}"
        }

        void stop() {
            server.stop(0)
        }

        private void respond(String path, int status, String body) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8)
            server.createContext(path) { exchange ->
                exchange.sendResponseHeaders(status, bytes.length)
                exchange.responseBody.write(bytes)
                exchange.close()
            }
        }
    }
}
