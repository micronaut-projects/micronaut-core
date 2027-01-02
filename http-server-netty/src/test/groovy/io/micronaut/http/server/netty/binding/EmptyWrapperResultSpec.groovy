/*
 * Copyright 2017-2021 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.server.netty.binding

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.TypeConverter
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

class EmptyWrapperResultSpec extends Specification {

    @Shared
    Map<Boolean, EmbeddedServer> servers = [true, false].collectEntries { notFound ->
        [notFound, ApplicationContext.run(EmbeddedServer, [
            'spec.name'                                  : 'EmptyWrapperResultSpec',
            'micronaut.server.not-found-on-missing-body': notFound
        ])]
    }

    @Shared
    Map<Boolean, BlockingHttpClient> clients = servers.collectEntries { notFound, server ->
        [notFound, server.applicationContext.createBean(HttpClient, server.URL).toBlocking()]
    }

    void cleanupSpec() {
        clients.values()*.close()
        servers.values()*.close()
    }

    @Unroll
    void "an empty wrapper is #status for #uri if a missing body is not found: #notFound"() {
        when:
        def result
        try {
            result = clients[notFound].exchange(HttpRequest.GET("/empty-wrapper$uri"), String).status()
        } catch (HttpClientResponseException e) {
            result = e.status
        }

        then:
        result == status

        where:
        [uri, notFound] << [
            ['/optional', '/optional-stage', '/optional-mono', '/box', '/box-stage', '/box-later-stage', '/box-mono', '/box-later-mono'],
            [true, false]
        ].combinations()
        status = notFound ? HttpStatus.NOT_FOUND : HttpStatus.NO_CONTENT
    }

    @Unroll
    void "#uri has the body #body"() {
        expect:
        clients[true].retrieve("/empty-wrapper$uri") == body

        where:
        uri              | body
        '/present'       | '{"value":1}'
        '/present-stage' | '{"value":1}'
        '/present-mono'  | '{"value":1}'
        '/undeclared'    | '{}'
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'EmptyWrapperResultSpec')
    static class BoxToOptionalConverter implements TypeConverter<Box, Optional> {

        @Override
        Optional<Optional> convert(Box object, Class<Optional> targetType, ConversionContext context) {
            Optional.of(Optional.ofNullable(object.value()))
        }
    }

    @Requires(property = 'spec.name', value = 'EmptyWrapperResultSpec')
    @Controller('/empty-wrapper')
    static class EmptyWrapperController {

        @Get('/optional')
        Optional<Integer> optional() {
            Optional.empty()
        }

        @Get('/optional-stage')
        CompletionStage<Optional<Integer>> optionalStage() {
            CompletableFuture.completedFuture(Optional.empty())
        }

        @Get('/optional-mono')
        Mono<Optional<Integer>> optionalMono() {
            Mono.just(Optional.empty())
        }

        @Get('/box')
        Box<Integer> box() {
            new Box<>(null)
        }

        @Get('/box-stage')
        CompletionStage<Box<Integer>> boxStage() {
            CompletableFuture.completedFuture(new Box<>(null))
        }

        @Get('/box-later-stage')
        CompletionStage<Box<Integer>> boxLaterStage() {
            boxLaterMono().toFuture()
        }

        @Get('/box-later-mono')
        Mono<Box<Integer>> boxLaterMono() {
            Mono.just(new Box<>(null)).delayElement(Duration.ofMillis(50))
        }

        @Get('/box-mono')
        Mono<Box<Integer>> boxMono() {
            Mono.just(new Box<>(null))
        }

        @Get('/present')
        Box<Integer> present() {
            new Box<>(1)
        }

        @Get('/present-stage')
        CompletionStage<Box<Integer>> presentStage() {
            CompletableFuture.completedFuture(new Box<>(1))
        }

        @Get('/present-mono')
        Mono<Box<Integer>> presentMono() {
            Mono.just(new Box<>(1))
        }

        @Get('/undeclared')
        Object undeclared() {
            new Box<>(null)
        }
    }
}
