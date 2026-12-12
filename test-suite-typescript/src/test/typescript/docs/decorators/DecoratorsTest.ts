import { BeanContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Audit, Orders } from "./audits";
import { ElectricEngine, Garage, V8Engine } from "./cylinders";

// The decorators of the page on Java annotations
@Property({ name: "spec.name", value: "DecoratorsTest" })
@Property({ name: "shop.enabled", value: "true" })
@Property({ name: "shop.limit", value: "5" })
@MicronautTest
export class DecoratorsTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private context!: BeanContext;

    @Inject
    private garage!: Garage;

    @Test
    async theDecoratorsOfTheControllerApply(): Promise<void> {
        Assertions.assertEquals("[]", await this.client.retrieve(HttpRequest.GET("/shop/items?page=1")));
        Assertions.assertEquals("[]", await this.client.retrieve(HttpRequest.GET("/shop/items")));
    }

    @Test
    theDeclaredQualifiersSelectTheBeans(): void {
        Assertions.assertTrue(this.garage.v8 instanceof V8Engine);
        Assertions.assertTrue(this.garage.fast instanceof ElectricEngine);
    }

    @Test
    aRepeatableAnnotationIsWrittenTwice(): void {
        const audits = this.context.getBeanDefinition(Orders).getAnnotationValuesByType(Audit);
        Assertions.assertEquals(2, audits.size());
        Assertions.assertEquals("created", audits.get(0).stringValue().orElseThrow());
        Assertions.assertEquals("paid", audits.get(1).stringValue().orElseThrow());
    }
}
