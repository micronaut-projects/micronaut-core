import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { RouteAttributes } from "java:io.micronaut.web.router";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "RouteMatchSpec" })
@MicronautTest
export class RouteMatchTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testRouteMatchRetrieval(): Promise<void> {
        Assertions.assertEquals("text/plain", await this.client.retrieve(HttpRequest.GET("/routeMatch").accept(MediaType.TEXT_PLAIN)));
    }
}

@Requires({ property: "spec.name", value: "RouteMatchSpec" })
@Controller
export class RouteMatchController {
    @Produces(MediaType.TEXT_PLAIN)
    @Get("/routeMatch")
//tag::routematch[]
    index(request: HttpRequest<any>): string | null {
        const routeMatch = RouteAttributes.getRouteMatch(request)
            .orElse(null);
//end::routematch[]
        if (routeMatch === null) {
            return null;
        }
        const produces = routeMatch.getRouteInfo().getProduces();
        return produces.length > 0 ? produces[0].toString() : null;
    }
}
