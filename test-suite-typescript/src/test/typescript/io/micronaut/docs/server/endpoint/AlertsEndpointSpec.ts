import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "AlertsEndpointSpec" })
@MicronautTest
export class AlertsEndpointSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testAddingAnAlert(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.POST("/alerts", "First alert").contentType(MediaType.TEXT_PLAIN_TYPE), JavaString);
            Assertions.fail("adding an alert is sensitive");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(401, (e as HttpClientResponseException).getStatus().getCode());
        }
    }

    @Test
    async testClearingAlerts(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.DELETE("/alerts"), JavaString);
            Assertions.fail("clearing the alerts is sensitive");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(401, (e as HttpClientResponseException).getStatus().getCode());
        }
    }
}

@Property({ name: "spec.name", value: "AlertsEndpointSpec" })
@Property({ name: "endpoints.alerts.add.sensitive", value: "false" })
@MicronautTest
export class AlertsEndpointNotSensitiveSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testAddingAnAlertNotSensitive(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.POST("/alerts", "First alert").contentType(MediaType.TEXT_PLAIN_TYPE), JavaString);
        Assertions.assertEquals(HttpStatus.OK, response!.status());

        const alerts = await this.client.exchange(HttpRequest.GET("/alerts"), Argument.LIST_OF_STRING);
        Assertions.assertEquals(HttpStatus.OK, alerts!.status());
        Assertions.assertEquals("First alert", alerts!.body()!.get(0));
    }
}
