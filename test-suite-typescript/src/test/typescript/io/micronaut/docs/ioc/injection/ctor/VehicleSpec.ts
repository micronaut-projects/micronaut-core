import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
export class VehicleSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testStartVehicle(): void {
        const vehicle = this.context.getBean(Vehicle);
        Assertions.assertEquals("Vrooom! 8", vehicle.start());
        Assertions.assertEquals("Vrooom! 6", Vehicle.create().start());
    }
}
