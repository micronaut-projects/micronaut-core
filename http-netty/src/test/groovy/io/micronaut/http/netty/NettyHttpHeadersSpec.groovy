package io.micronaut.http.netty

import io.micronaut.http.MediaType
import spock.lang.Specification

class NettyHttpHeadersSpec extends Specification {
    def validation(String key, String value) {
        given:
        def headers = new NettyHttpHeaders()

        when:
        headers.add(key, value)
        then:
        thrown IllegalArgumentException

        when:
        headers.set(key, value)
        then:
        thrown IllegalArgumentException

        where:
        key       | value
        "foo bar" | "baz"
        "fooä"    | "baz"
        null    | "baz"
        ""    | "baz"
        "foo"     | "bar\nbaz"
    }

    def "repeated Accept fields keep their order, as one comma-separated field does"() {
        given:
        def repeated = new NettyHttpHeaders()
        repeated.add("Accept", "application/json")
        repeated.add("Accept", "text/plain")
        repeated.add("Accept", "text/html")
        def combined = new NettyHttpHeaders()
        combined.add("Accept", "application/json, text/plain, text/html")

        expect:
        repeated.accept() == [MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_PLAIN_TYPE, MediaType.TEXT_HTML_TYPE]
        repeated.accept() == combined.accept()
    }
}
