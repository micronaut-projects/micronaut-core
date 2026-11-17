import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine } from "../annotationmember/Engine";
import { Vehicle } from "./Vehicle";

// tag::imports[]
import { Any } from "java:io.micronaut.context.annotation";
import { Inject } from "java:jakarta.inject";
// end::imports[]

@Property({ name: "spec.name", value: "VehicleAnySpec" })
@MicronautTest
export class VehicleSpec {

    // tag::any[]
    @Inject @Any
    engine!: Engine;
    // end::any[]

    @Inject
    vehicle!: Vehicle;

    @Test
    testEngine(): void {
        Assertions.assertNotNull(this.engine);
    }

    @Test
    testStartsTheEngines(): void {
        this.vehicle.startAll();
        Assertions.assertTrue(this.vehicle.engineProvider.isPresent());
        Assertions.assertEquals(2, this.vehicle.engineProvider.stream().count());
    }
}
