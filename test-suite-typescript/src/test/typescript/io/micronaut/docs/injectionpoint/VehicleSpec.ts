import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
@Property({ name: "spec.name", value: "VehicleInjectinoPointSpec" })
export class VehicleSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testStartVehicle(): void {
        const vehicle = this.context.getBean(Vehicle);
        console.log(vehicle.start());

        Assertions.assertEquals("Starting V6", vehicle.start());
    }
}
