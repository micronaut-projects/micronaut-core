/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.docs.http.client.proxy

import io.micronaut.context.annotation.Requires
import io.micronaut.core.util.StringUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.client.ProxyHttpClient
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

/**
 * Proxies {@code /gateway/**} to {@code /upstream/**} and answers anything but a {@code 2xx}
 * upstream response itself, discarding the upstream response.
 */
@Requires(property = 'spec.name', value = 'DiscardingProxyFilterSpec')
@Filter('/gateway/**')
class DiscardingProxyFilter implements HttpServerFilter {

    private final ProxyHttpClient proxyHttpClient
    private final EmbeddedServer embeddedServer

    DiscardingProxyFilter(ProxyHttpClient proxyHttpClient, EmbeddedServer embeddedServer) {
        this.proxyHttpClient = proxyHttpClient
        this.embeddedServer = embeddedServer
    }

    @Override
    Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        HttpRequest<?> upstreamRequest = request.mutate()
                .uri { UriBuilder b ->
                    b.with {
                        scheme('http')
                        host(embeddedServer.host)
                        port(embeddedServer.port)
                        replacePath(StringUtils.prependUri('/upstream', request.path.substring('/gateway'.length())))
                    }
                }
        // tag::discard[]
        Flux.from(proxyHttpClient.proxy(upstreamRequest))
                .map { MutableHttpResponse<?> upstream ->
                    int code = upstream.code() // <1>
                    if (code >= 200 && code < 300) {
                        return upstream // <2>
                    }
                    proxyHttpClient.discard(upstream) // <3>
                    return HttpResponse.status(HttpStatus.BAD_GATEWAY) // <4>
                }
        // end::discard[]
    }
}
