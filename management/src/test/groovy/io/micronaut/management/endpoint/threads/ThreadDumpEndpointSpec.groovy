package io.micronaut.management.endpoint.threads

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Issue
import spock.lang.Specification

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/9573")
class ThreadDumpEndpointSpec extends Specification {

    void "test thread dump endpoint"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ['spec.name': getClass().simpleName, 'endpoints.threaddump.sensitive': false], "test")
        HttpClient rxClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())

        when:
        def response = rxClient.exchange(HttpRequest.GET("/threaddump"), Argument.listOf(Map)).blockFirst()
        def result = response.body()
        Map thread = result.find { !(it.stackTrace ?: []).isEmpty() }

        then:
        response.code() == HttpStatus.OK.code
        result.size() > 0
        result.every { it.threadName instanceof String && it.threadId instanceof Number }
        result.every { it.threadState instanceof String }

        and: "the stack frames come back as populated objects"
        thread != null
        with(thread.stackTrace.first()) {
            className instanceof String && !className.isEmpty()
            methodName instanceof String && !methodName.isEmpty()
            lineNumber instanceof Number
        }

        cleanup:
        rxClient.close()
        embeddedServer?.close()
    }
}
