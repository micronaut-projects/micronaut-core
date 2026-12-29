package io.micronaut.http.server.cors

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * When a preflight asks for a forwarding header and has no Host header, the drive-by-localhost guard reads the
 * host of the request URI, which keeps the brackets of an IPv6 literal.
 */
class CorsLocalhostUriHostSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
            'micronaut.server.cors.enabled'               : true,
            'micronaut.server.cors.configurations.any.allowed-origins': '*',
            'micronaut.server.host-resolution.host-header': 'X-Forwarded-Host',
    ])

    void "a loopback URI host #host is local without a Host header"(String host) {
        given:
        CorsFilter filter = context.getBean(CorsFilter)
        def request = HttpRequest.OPTIONS("http://${host}:8080/state")
                .header('Origin', 'http://evil.example')
                .header('Access-Control-Request-Method', 'POST')
                .header('Access-Control-Request-Headers', 'x-forwarded-host')

        expect:
        !request.headers.contains('Host')
        filter.filterPreFlightRequest(request).tryCompleteValue().status() == HttpStatus.FORBIDDEN

        where:
        host << ['localhost', '127.0.0.1', '[::1]', '[0:0:0:0:0:0:0:1]']
    }
}
