// tag::imports[]
import { Bean, Property, Replaces, Requires } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine } from "./Engine";
import { Vehicle } from "./Vehicle";
// end::imports[]

// tag::class[]
export class MockEngine implements Engine {
    start(): string {
        return "Mock Started";
    }
}

// end::class[]
@Property({ name: "spec.name", value: "VehicleFactoriesSpec" })
// tag::class[]
@MicronautTest
export class VehicleMockSpec {
    @Requires({ beans: VehicleMockSpec })
    @Bean @Replaces(Engine)
    mockEngine: Engine = new MockEngine(); // <1>

    @Inject vehicle!: Vehicle; // <2>

    @Test
    testStartEngine(): void {
        const result = this.vehicle.start();
        Assertions.assertEquals("Mock Started", result); // <3>
    }
}
// end::class[]
