// tag::imports[]
import { StringUtils } from "java:io.micronaut.core.util";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { Filter } from "java:io.micronaut.http.annotation";
import { ProxyHttpClient } from "java:io.micronaut.http.client";
import { HttpServerFilter, ServerFilterChain } from "java:io.micronaut.http.filter";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
// end::imports[]

// tag::class[]
@Filter("/proxy/**")
export class ProxyFilter implements HttpServerFilter.Required { // <1>

    constructor(private readonly client: ProxyHttpClient,
                private readonly embeddedServer: EmbeddedServer) { // <2>
    }

    async *doFilter(request: HttpRequest<any>,
                    chain: ServerFilterChain): AsyncGenerator<MutableHttpResponse<any>> {
        const responses = this.client.proxy( // <3>
            request.mutate() // <4>
                .uri(b => b // <5>
                    .scheme("http")
                    .host(this.embeddedServer.getHost())
                    .port(this.embeddedServer.getPort())
                    .replacePath(StringUtils.prependUri(
                        "/real",
                        request.getPath().substring("/proxy".length)
                    ))
                )
                .header("X-My-Request-Header", "XXX") // <6>
        );
        for await (const response of responses) {
            yield response.header("X-My-Response-Header", "YYY");
        }
    }
}
// end::class[]
