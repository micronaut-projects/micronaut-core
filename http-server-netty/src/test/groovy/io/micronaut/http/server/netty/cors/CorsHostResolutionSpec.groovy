package io.micronaut.http.server.netty.cors

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification

import java.nio.charset.StandardCharsets

/**
 * The drive-by localhost protection with {@code micronaut.server.host-resolution}: the headers of a proxy are trusted,
 * and a page of another site cannot get to send them.
 */
class CorsHostResolutionSpec extends Specification {

    private static final String RESOLUTION = 'micronaut.server.host-resolution.'

    void "an application is served to its own pages behind a proxy that sends a loopback Host with #config, CORS enabled #cors and bound to #bind"() {
        given:
        EmbeddedServer server = run(config + ['micronaut.server.cors.enabled': cors, 'micronaut.server.cors.configurations.any.allowed-origins': '*'] + (bind ? ['micronaut.server.host': bind] : [:]))

        expect:
        send(server, 'POST', "127.0.0.1:${server.port}", 'https://app.example.com', headers + ['Sec-Fetch-Site': 'same-origin']).contains(' 200 ')

        cleanup:
        server.close()

        where:
        [config, headers, cors, bind] << [
                [
                        [[(RESOLUTION + 'host-header'): 'X-Original-Host'], ['X-Original-Host': 'app.example.com']],
                        [[(RESOLUTION + 'host-header'): 'X-Forwarded-Host'], ['X-Forwarded-Host': 'app.example.com']],
                        [[(RESOLUTION + 'allow-xforwarded'): true], ['X-Forwarded-Host': 'app.example.com']],
                        [[(RESOLUTION + 'allow-forwarded'): true], ['Forwarded': 'host=app.example.com']],
                ],
                [false, true],
                [null, '127.0.0.1'],
        ].combinations().collect { it[0] + it[1..2] }
    }

    void "a cross-origin request to localhost without the headers of a proxy is denied with #config"() {
        given:
        EmbeddedServer server = run(config + ['micronaut.server.cors.enabled': cors, 'micronaut.server.cors.configurations.any.allowed-origins': '*'])

        expect:
        send(server, 'POST', "localhost:${server.port}", 'https://other.example', headers).contains(' 403 ')

        cleanup:
        server.close()

        where:
        config                                               | headers                                  | cors
        [(RESOLUTION + 'host-header'): 'X-Original-Host']    | [:]                                      | true
        [(RESOLUTION + 'host-header'): 'X-Original-Host']    | ['X-Forwarded-Host': 'app.example.com']  | true
        [(RESOLUTION + 'protocol-header'): 'X-Scheme']       | [:]                                      | true
        [(RESOLUTION + 'protocol-header'): 'X-Scheme']       | ['X-Scheme': 'https']                    | false
        [:]                                                  | ['X-Forwarded-Host': 'app.example.com']  | true
        [:]                                                  | ['Forwarded': 'host=app.example.com']    | false
    }

    void "the preflight to #host from #origin that asks for #requested is answered with #status, pass-through #passThrough"() {
        given:
        EmbeddedServer server = run([
                (RESOLUTION + 'host-header')                 : 'X-Original-Host',
                (RESOLUTION + 'protocol-header')             : 'X-Scheme',
                (RESOLUTION + 'port-header')                 : 'X-Port',
                'micronaut.server.cors.enabled'              : true,
                'micronaut.server.cors.configurations.any.allowed-origins': '*',
                'micronaut.server.cors.localhost-pass-through': passThrough,
        ])

        when:
        String response = send(server, 'OPTIONS', host.replace('PORT', String.valueOf(server.port)), origin,
                ['Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': requested])

        then:
        response.contains(" $status ")
        response.toLowerCase().contains('access-control-allow-origin') == (status == 200)

        cleanup:
        server.close()

        where:
        host              | origin                  | requested                         | passThrough | status
        'localhost:PORT'  | 'https://other.example' | 'x-original-host'                 | false       | 403
        '[::1]:PORT'      | 'https://other.example' | 'content-type,x-original-host'    | false       | 403
        'localhost:PORT'  | 'https://other.example' | 'content-type, X-Scheme'          | false       | 403
        'localhost:PORT'  | 'https://other.example' | 'x-port'                          | false       | 403
        'localhost:PORT'  | 'https://other.example' | 'x-forwarded-host'                | false       | 403
        'localhost:PORT'  | 'https://other.example' | 'forwarded'                       | false       | 403
        'localhost:PORT'  | 'https://other.example' | 'content-type'                    | false       | 200
        'localhost:PORT'  | 'http://localhost:3000' | 'x-original-host'                 | false       | 200
        'app.example.com' | 'https://other.example' | 'x-original-host'                 | false       | 200
        'localhost:PORT'  | 'https://other.example' | 'x-original-host'                 | true        | 200
    }

    void "a configuration that names the origin grants the preflight after one of any origin, origin check #originCheck"() {
        given:
        Map<String, Object> configurations = [:]
        configurations['any'] = ['allowed-origins': '*']
        configurations['named'] = ['allowed-origins': ['https://app.example.com'], 'allowed-headers': ['X-Original-Host']]
        EmbeddedServer server = run([
                (RESOLUTION + 'host-header')         : 'X-Original-Host',
                'micronaut.server.cors.enabled'      : true,
                'micronaut.server.cors.origin-check' : originCheck,
                'micronaut.server.cors.configurations': configurations,
        ])
        def preflight = { String origin, String header ->
            send(server, 'OPTIONS', "localhost:${server.port}", origin,
                    ['Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': header])
        }

        expect:
        preflight('https://app.example.com', 'x-original-host').contains(' 200 ')
        preflight('https://app.example.com', 'x-forwarded-host').contains(' 403 ')
        preflight('https://other.example', 'x-original-host').contains(' 403 ')

        cleanup:
        server.close()

        where:
        originCheck << ['none', 'localhost', 'all']
    }

    void "the preflight that asks for a header of a proxy is refused when CORS is disabled"() {
        given:
        EmbeddedServer server = run([(RESOLUTION + 'host-header'): 'X-Original-Host'])

        expect:
        send(server, 'OPTIONS', "localhost:${server.port}", 'https://other.example',
                ['Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'x-original-host']).contains(' 403 ')

        cleanup:
        server.close()
    }

    private static EmbeddedServer run(Map<String, Object> config) {
        return ApplicationContext.run(EmbeddedServer, ['spec.name': 'CorsHostResolutionSpec'] + config)
    }

    private static String send(EmbeddedServer server, String method, String host, String origin, Map<String, String> headers) {
        StringBuilder request = new StringBuilder("$method /cors-host-resolution HTTP/1.1\r\nHost: $host\r\nOrigin: $origin\r\n")
        headers.each { k, v -> request.append("$k: $v\r\n") }
        request.append('Content-Length: 0\r\nConnection: close\r\n\r\n')
        Socket socket = new Socket('127.0.0.1', server.port)
        try {
            socket.soTimeout = 10_000
            socket.outputStream.write(request.toString().getBytes(StandardCharsets.US_ASCII))
            socket.outputStream.flush()
            return socket.inputStream.getText('US-ASCII')
        } finally {
            socket.close()
        }
    }

    @Requires(property = 'spec.name', value = 'CorsHostResolutionSpec')
    @Controller('/cors-host-resolution')
    static class StateController {
        @Post
        String state() {
            return 'ok'
        }
    }
}
