import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
export class VehicleSpec {
    @Inject
    private vehicle!: Vehicle;

    @Test
    testStartVehicle(): void {
        // throws where the method was not given the engine
        this.vehicle.start();
    }
}
