package io.micronaut.core.io.socket

import spock.lang.Specification

class LoopbackHostsSpec extends Specification {

    def 'hostName of #value is #name'() {
        expect:
        LoopbackHosts.hostName(value) == name

        where:
        value                 | name
        'LocalHost:8080'      | 'localhost'
        'app.localhost.'      | 'app.localhost'
        '[::1]:8080'          | '[::1]'
        '::1'                 | '[::1]'
        '[feed.de]'           | null // brackets hold an IPv6 address, which has a colon
        '[abc]'               | null
        '[::1]x'              | null
        'a b'                 | null
        'host:port'           | null
    }

    def 'isLoopbackName of #name is #loopback'() {
        expect:
        LoopbackHosts.isLoopbackName(name) == loopback

        where:
        name                 | loopback
        'localhost'          | true
        'app.localhost'      | true
        '127.0.0.1'          | true
        '127.255.0.9'        | true
        '[::1]'              | true
        '[::ffff:127.0.0.1]' | true
        '[::2]'              | false
        '128.0.0.1'          | false
        '127.0.0.256'        | false
        'localhost.example'  | false
        // never resolved: a name in brackets is no literal
        '[abc.de]'           | false
        '[1.2.3.4.5]'        | false
    }
}
