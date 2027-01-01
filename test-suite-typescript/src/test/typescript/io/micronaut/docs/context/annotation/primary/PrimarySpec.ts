import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ColorPicker } from "./ColorPicker";

@Property({ name: "spec.name", value: "primaryspec" })
@MicronautTest
export class PrimarySpec {

    @Inject
    private colorPickers!: ColorPicker[];

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testPrimaryAnnotatedBeanIsInjectedWhenMultipleOptionsExist(): Promise<void> {
        Assertions.assertEquals(2, this.colorPickers.length);

        const rsp = await this.client.exchange(HttpRequest.GET("/testPrimary"), JavaString);

        Assertions.assertEquals(HttpStatus.OK, rsp!.status());
        Assertions.assertEquals("green", rsp!.body());
    }
}
