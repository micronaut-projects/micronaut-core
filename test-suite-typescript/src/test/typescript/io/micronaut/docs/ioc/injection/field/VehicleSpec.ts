import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine, Vehicle } from "./Vehicle";

@MicronautTest
export class VehicleSpec {
    @Inject
    private vehicle!: Vehicle;

    @Test
    testStartVehicle(): void {
        this.vehicle.start();

        Assertions.assertTrue(this.vehicle.engine instanceof Engine);
    }
}
