package io.micronaut.management.endpoint.threads

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Issue
import spock.lang.Specification

import java.lang.management.ThreadInfo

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

    void "test the configured naming strategy applies to the thread dump"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
                'spec.name': getClass().simpleName,
                'endpoints.threaddump.sensitive': false,
                'jackson.property-naming-strategy': 'SNAKE_CASE'], "test")
        HttpClient rxClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())

        when:
        List<Map> result = rxClient.exchange(HttpRequest.GET("/threaddump"), Argument.listOf(Map)).blockFirst().body()
        Map thread = result.find { !(it.stack_trace ?: []).isEmpty() }

        then:
        result.every { it.thread_id instanceof Number && it.thread_name instanceof String && !it.containsKey("threadId") }
        thread.stack_trace.first().class_name instanceof String
        thread.stack_trace.first().method_name instanceof String

        cleanup:
        rxClient.close()
        embeddedServer?.close()
    }

    void "test the default mapper is still a ThreadInfoMapper of ThreadInfo"() {
        given:
        ApplicationContext context = ApplicationContext.run(['endpoints.threaddump.enabled': true])

        expect:
        context.getBean(Argument.of(ThreadInfoMapper, ThreadInfo)) != null

        cleanup:
        context.close()
    }
}
