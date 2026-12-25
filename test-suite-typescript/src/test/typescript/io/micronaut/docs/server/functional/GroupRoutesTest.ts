import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { GroupItem } from "./GroupRoutes";

@MicronautTest
@Property({ name: "spec.name", value: "GroupRoutesTest" })
export class GroupRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    private async refused(request: HttpRequest<unknown>): Promise<HttpClientResponseException> {
        try {
            await this.client.exchange(request, JavaString);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e;
            }
            throw e;
        }
        return Assertions.fail("the request is refused");
    }

    private async exchange(request: HttpRequest<unknown>): Promise<HttpResponse<string>> {
        return (await this.client.exchange(request, JavaString))!;
    }

    @Test
    async theGroupFiltersApplyToEveryRouteOfTheGroup(): Promise<void> {
        const orders = await this.exchange(HttpRequest.GET("/api/orders").header("X-Tenant", "acme"));
        Assertions.assertEquals("orders of acme", orders.body());
        Assertions.assertEquals("v1", orders.getHeaders().get("X-Api"));
        Assertions.assertEquals("api", orders.getHeaders().get("X-Served-By"));

        const noTenant = await this.refused(HttpRequest.GET("/api/orders"));
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, noTenant.getStatus());
        Assertions.assertEquals("v1", noTenant.getResponse().getHeaders().get("X-Api"));
    }

    @Test
    async aRouteWithoutAPathIsAtThePrefixOfTheGroup(): Promise<void> {
        Assertions.assertEquals("api of acme", await this.client.retrieve(HttpRequest.GET("/api").header("X-Tenant", "acme")));
    }

    @Test
    async aNestedGroupAddsItsFilters(): Promise<void> {
        const forbidden = await this.refused(HttpRequest.GET("/api/admin/users").header("X-Tenant", "acme"));
        Assertions.assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatus());
        Assertions.assertEquals("users",
            await this.client.retrieve(HttpRequest.GET("/api/admin/users").header("X-Tenant", "acme").header("X-Role", "admin")));
    }

    @Test
    async routeFiltersChangeTheRequestAndReplaceTheResponse(): Promise<void> {
        Assertions.assertEquals("report 7 as summary",
            await this.client.retrieve(HttpRequest.GET("/api/reports/7").header("X-Tenant", "acme")));
        const gone = await this.refused(HttpRequest.GET("/api/reports/7").header("X-Tenant", "acme").header("X-Legacy", "true"));
        Assertions.assertEquals(HttpStatus.GONE, gone.getStatus());
    }

    @Test
    async serverFiltersFilterEveryRequestOfTheirPatterns(): Promise<void> {
        const notFound = await this.refused(HttpRequest.GET("/api/missing").header("X-Tenant", "acme"));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus());
        Assertions.assertEquals("api", notFound.getResponse().getHeaders().get("X-Served-By"));
        Assertions.assertNull(notFound.getResponse().getHeaders().get("X-Api"));

        Assertions.assertEquals("orders of acme", await this.client.retrieve(HttpRequest.GET("/v1/orders").header("X-Tenant", "acme")));
    }

    @Test
    async theRoutesOfAGroupHaveItsMediaTypesAndItsExecutor(): Promise<void> {
        const saved = await this.exchange(HttpRequest.POST("/notes", "hello").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("saved hello", saved.body());
        Assertions.assertEquals(MediaType.TEXT_PLAIN, saved.getContentType().map(type => type.getName()).orElse(null));
        const unsupported = await this.refused(HttpRequest.POST("/notes", "{}").contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, unsupported.getStatus());

        Assertions.assertEquals("saved pen", await this.client.retrieve(HttpRequest.POST("/notes/items", new GroupItem(1, "pen"))
            .contentType(MediaType.APPLICATION_JSON_TYPE)));
        Assertions.assertEquals("1", await this.client.retrieve(HttpRequest.GET("/notes/count")));

        const drafts = await this.exchange(HttpRequest.GET("/notes/drafts"));
        Assertions.assertEquals(MediaType.APPLICATION_JSON, drafts.getContentType().map(type => type.getName()).orElse(null));
        Assertions.assertEquals("[{\"id\":1,\"name\":\"draft\"}]", drafts.body());
        const notAcceptable = await this.refused(HttpRequest.GET("/notes/drafts").accept(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals(HttpStatus.NOT_ACCEPTABLE, notAcceptable.getStatus());
    }

    @Test
    async aFilterRunsOnItsExecutorAndTheDeclarationContinuesWithAnd(): Promise<void> {
        const audited = await this.exchange(HttpRequest.GET("/audit/1"));
        Assertions.assertEquals("true", audited.header("X-Audited"));
        // a function stays on the event loop that registered it, whichever executor the filter names
        Assertions.assertNotEquals("audited on none", audited.body());
    }
}
