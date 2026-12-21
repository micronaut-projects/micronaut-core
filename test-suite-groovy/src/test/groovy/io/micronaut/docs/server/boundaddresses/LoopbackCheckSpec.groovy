package io.micronaut.docs.server.boundaddresses

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Specification

class LoopbackCheckSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "server bound to #host: loopback only is #loopbackOnly"() {
        given:
        context = contextWithHost(host)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()

        expect:
        !server.boundAddresses.isEmpty()
        context.getBean(LoopbackCheck).isLoopbackOnly(server) == loopbackOnly

        where:
        host        || loopbackOnly
        '127.0.0.1' || true
        '0.0.0.0'   || false
    }

    void "server with unknown addresses is not loopback only"() {
        given:
        context = contextWithHost('127.0.0.1')
        EmbeddedServer server = context.getBean(EmbeddedServer) // not started

        expect:
        server.boundAddresses.isEmpty()
        !context.getBean(LoopbackCheck).isLoopbackOnly(server)
    }

    private static ApplicationContext contextWithHost(String host) {
        ApplicationContext.run([
            'micronaut.server.host': host,
            'micronaut.server.port': -1
        ])
    }
}
