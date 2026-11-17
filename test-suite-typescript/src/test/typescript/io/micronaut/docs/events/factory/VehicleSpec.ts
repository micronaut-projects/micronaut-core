import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
@Property({ name: "spec.name", value: "VehicleEventsFactory" })
export class VehicleSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testStartVehicle(): void {
        // tag::start[]
        const vehicle = this.context.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Starting V8 [rodLength=6.6]", vehicle.start());
    }
}
