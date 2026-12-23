package io.micronaut.http.server.cors

import io.micronaut.http.HttpRequest
import spock.lang.Specification

/**
 * The target of a request is the host that the host resolution tells: it reads a forwarding header only when it is
 * configured to.
 */
class CorsTargetLocalSpec extends Specification {

    void "a request with the resolved host #resolved is local: #local"(String resolved, boolean local) {
        given:
        def request = HttpRequest.POST('http://127.0.0.1:8080/state', 'x').header('Host', '127.0.0.1:8080')

        expect:
        CorsFilter.isTargetLocal({ resolved }, request) == local

        where:
        resolved                     | local
        'http://[::1]:8080'          | true
        'http://localhost:8080'      | true
        null                         | true
        'https://public.example.com' | false
    }
}
