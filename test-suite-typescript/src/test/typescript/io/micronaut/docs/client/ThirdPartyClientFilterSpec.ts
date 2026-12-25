import { Property, Requires, Value } from "java:io.micronaut.context.annotation";
import { HttpRequest, MutableHttpRequest } from "java:io.micronaut.http";
import { ClientFilter, Controller, Get, Header, RequestFilter } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Base64 } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

/*
//tag::bintrayApiConstants[]
class BintrayApi {
    static readonly URL = "https://api.bintray.com";
}
//end::bintrayApiConstants[]
*/

class BintrayApi {
    static readonly URL = "/";
}

const token = "XXXX";
const username = "john";

@Property({ name: "spec.name", value: "ThirdPartyClientFilterSpec" })
@Property({ name: "bintray.username", value: "john" })
@Property({ name: "bintray.token", value: "XXXX" })
@Property({ name: "bintray.organization", value: "grails" })
@MicronautTest
export class ThirdPartyClientFilterSpec {
    @Inject
    private bintrayService!: BintrayService;

    @Test
    async aClientFilterIsAppliedToTheRequestAndAddsTheAuthroizationHeader(): Promise<void> {
        const response = await this.bintrayService.fetchRepositories();

        const encoded = Base64.getEncoder().encodeToString(bytes(username + ":" + token));
        const expected = "Basic " + encoded;

        Assertions.assertEquals(expected, response!.body());
    }
}

@Requires({ property: "spec.name", value: "ThirdPartyClientFilterSpec" })
@Controller("/repos")
export class HeaderController {

    @Get("/grails")
    echoAuthorization(@Header authorization: string): string {
        return authorization;
    }
}

@Requires({ property: "spec.name", value: "ThirdPartyClientFilterSpec" })
//tag::bintrayService[]
@Singleton
export class BintrayService {
    constructor(
            @Client(BintrayApi.URL) private readonly client: HttpClient, // <1>
            @Value("${bintray.organization}") private readonly org: string) {
    }

    async fetchRepositories() {
        return await this.client.exchange(HttpRequest.GET(
            "/repos/" + this.org), JavaString); // <2>
    }

    async fetchPackages(repo: string) {
        return await this.client.exchange(HttpRequest.GET(
            "/repos/" + this.org + "/" + repo + "/packages"), JavaString); // <2>
    }
}
//end::bintrayService[]

@Requires({ property: "spec.name", value: "ThirdPartyClientFilterSpec" })
//tag::bintrayFilter[]
@ClientFilter("/repos/**") // <1>
export class BintrayFilter {
    constructor(
            @Value("${bintray.username}") private readonly username: string, // <2>
            @Value("${bintray.token}") private readonly token: string) { // <2>
    }

    @RequestFilter
    filter(request: MutableHttpRequest<any>): void {
        request.basicAuth(this.username, this.token); // <3>
    }
}
//end::bintrayFilter[]

function bytes(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
