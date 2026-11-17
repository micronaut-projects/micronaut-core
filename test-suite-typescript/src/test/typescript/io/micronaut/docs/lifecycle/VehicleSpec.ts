import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { V8Engine } from "./V8Engine";
import { Vehicle } from "./Vehicle";

@MicronautTest
@Property({ name: "spec.name", value: "VehicleLifecycleSpec" })
export class VehicleSpec {
    @Inject
    private context!: ApplicationContext;

    @Inject
    private injected!: Vehicle;

    @Test
    testStartVehicle(): void {
        // tag::start[]
        const vehicle = this.context.getBean(Vehicle);

        console.log(vehicle.start());
        // end::start[]

        const engine = this.injected.engine;
        Assertions.assertTrue(engine instanceof V8Engine);
        Assertions.assertTrue(engine instanceof V8Engine && engine.isInitialized());
    }
}
