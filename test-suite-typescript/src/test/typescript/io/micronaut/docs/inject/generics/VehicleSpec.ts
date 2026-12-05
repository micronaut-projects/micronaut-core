import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@Property({ name: "spec.name", value: "VehicleGenericsSpec" })
@MicronautTest
export class VehicleSpec {
    constructor(private readonly vehicle: Vehicle) {
    }

    @Test
    testStartVehicle(): void {
        Assertions.assertEquals("Starting V8", this.vehicle.start());
        const cylinders = this.vehicle.v6Engines.map(engine => engine.getCylinders());
        Assertions.assertEquals(1, cylinders.length);
        Assertions.assertEquals(6, cylinders[0]);
    }
}
