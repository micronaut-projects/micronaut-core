package io.micronaut.http.server.netty.filters

import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.annotation.SingleResult
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.netty.AbstractMicronautSpec
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.Issue

import java.time.Duration
import java.util.concurrent.CompletableFuture

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/10844")
class ResponseFilterIgnoredErrorSpec extends AbstractMicronautSpec {

    void "a response filter gets a response when a #type route fails with an error of a closed connection"() {
        when:
        client.exchange("/ignored-error/$type")

        then: "the filter added its header, so its response argument was not null"
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.BAD_REQUEST
        e.response.header("X-Filtered") == "true"

        where:
        type << ["blocking", "future", "publisher"]
    }

    @Requires(property = "spec.name", value = "ResponseFilterIgnoredErrorSpec")
    @Controller("/ignored-error")
    static class FailingController {

        @Get("/blocking")
        String blocking() {
            throw connectionReset()
        }

        @Get("/future")
        CompletableFuture<String> future() {
            Mono.from(publisher()).toFuture()
        }

        @Get("/publisher")
        @SingleResult
        Publisher<String> publisher() {
            // fails after the route returned, as the error of a connection does
            Mono.delay(Duration.ofMillis(50)).then(Mono.<String> error(connectionReset()))
        }

        private static IOException connectionReset() {
            // one of the messages RouteExecutor ignores
            new IOException("Connection reset by peer")
        }
    }

    @Requires(property = "spec.name", value = "ResponseFilterIgnoredErrorSpec")
    @ServerFilter("/ignored-error/**")
    static class HeaderFilter {

        @ResponseFilter
        void addHeader(MutableHttpResponse<?> response) {
            response.header("X-Filtered", "true")
        }
    }
}
