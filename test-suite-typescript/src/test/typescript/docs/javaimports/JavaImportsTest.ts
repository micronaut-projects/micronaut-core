import { BeanContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { describe, Payments } from "./classes";
import { Orders } from "./exceptions";
import { Statuses } from "./imports";

// The Java types of the page on importing Java
@Property({ name: "spec.name", value: "JavaImportsTest" })
@MicronautTest
export class JavaImportsTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private context!: BeanContext;

    @Inject
    private statuses!: Statuses;

    @Inject
    private orders!: Orders;

    @Test
    theImportedTypesAreTheJavaTypes(): void {
        Assertions.assertEquals(404, this.statuses.notFound());
        Assertions.assertTrue(this.statuses.running());
        const page = this.statuses.first();
        Assertions.assertEquals(1, page.number);
        Assertions.assertEquals(20, page.size);
    }

    @Test
    async bytesFromJavaAreHandedBack(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "notes.txt", MediaType.TEXT_PLAIN_TYPE, new TextEncoder().encode("hello"))
            .addPart("fileName", "notes")
            .build();
        const text = await this.client.retrieve(
            HttpRequest.POST("/javaimports/bytes", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );
        Assertions.assertEquals("5 bytes", text);
    }

    @Test
    aClassOfJavaLangIsTheClassOfItsValue(): void {
        const definition = this.context.getBeanDefinition(Payments);
        const request = HttpRequest.GET("/");
        Assertions.assertEquals("string none pay", describe(request, definition));
        request.setAttribute("name", "Sam");
        Assertions.assertEquals("string Sam pay", describe(request, definition));
    }

    @Test
    aJavaExceptionIsCaughtAsAnObjectOfItsClass(): void {
        Assertions.assertEquals("reserved tea", this.orders.order("tea"));
        Assertions.assertEquals("coffee is sold out", this.orders.order("coffee"));
    }
}
