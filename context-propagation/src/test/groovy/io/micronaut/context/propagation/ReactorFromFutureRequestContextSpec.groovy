package io.micronaut.context.propagation

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.propagation.ReactorPropagation
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.context.ServerHttpRequestContext
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/5549")
class ReactorFromFutureRequestContextSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ReactorFromFutureRequestContextSpec'])

    @Shared
    @AutoCleanup
    HttpClient client = HttpClient.create(embeddedServer.URL)

    void "the request is available after #path when the future completes on a plain thread"() {
        expect:
        client.toBlocking().retrieve("/from-future/$path") == "Hello /from-future/$path"

        where:
        path << ['flux', 'mono', 'supplier', 'reactor-context']
    }

    @Requires(property = 'spec.name', value = 'ReactorFromFutureRequestContextSpec')
    @Controller('/from-future')
    static class FromFutureController {

        @Get(value = '/flux', produces = MediaType.TEXT_PLAIN)
        Flux<String> flux() {
            Mono.fromFuture(calculateAsync()).flux().flatMap { v -> Flux.just(v + currentPath()) }
        }

        @Get(value = '/mono', produces = MediaType.TEXT_PLAIN)
        Mono<String> mono() {
            Mono.fromFuture(calculateAsync()).map { v -> v + currentPath() }
        }

        @Get(value = '/supplier', produces = MediaType.TEXT_PLAIN)
        Mono<String> supplier() {
            Mono.fromFuture { -> calculateAsync() }.map { v -> v + currentPath() }
        }

        @Get(value = '/reactor-context', produces = MediaType.TEXT_PLAIN)
        Mono<String> reactorContext() {
            Mono.fromFuture(calculateAsync()).flatMap { v ->
                Mono.deferContextual { contextView ->
                    Mono.just(v + ReactorPropagation.findContextElement(contextView, ServerHttpRequestContext)
                        .map { it.httpRequest.path }
                        .orElse('nok'))
                }
            }
        }

        private static String currentPath() {
            ServerRequestContext.currentRequest().map { it.path }.orElse('nok')
        }

        private static CompletableFuture<String> calculateAsync() {
            def future = new CompletableFuture<String>()
            Thread.start {
                sleep(200)
                future.complete('Hello ')
            }
            future
        }
    }
}
