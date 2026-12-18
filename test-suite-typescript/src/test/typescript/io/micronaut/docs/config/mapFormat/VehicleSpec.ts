import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

// tag::start[]
@MicronautTest
@Property({ name: "my.engine.cylinders", value: "8" })
@Property({ name: "my.engine.sensors.0", value: "thermostat" })
@Property({ name: "my.engine.sensors.1", value: "fuel pressure" })
@Property({ name: "spec.name", value: "VehicleMapFormatSpec" })
export class VehicleSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicle(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Engine Starting V8 [sensors=2]", vehicle.start());
        // tag::start[]
    }
}
// end::start[]
