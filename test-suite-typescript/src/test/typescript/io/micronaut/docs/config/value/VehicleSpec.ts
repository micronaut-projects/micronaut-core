import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

// Java starts a context with other properties in each test. A test of TypeScript is given its context, so there is
// one test class for each set of properties.

// tag::start[]
@MicronautTest
@Property({ name: "spec.name", value: "VehicleValueSpec" })
@Property({ name: "my.engine.cylinders", value: "8" })
export class VehicleSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicleWithConfiguration(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Starting V8 Engine", vehicle.start());
        // tag::start[]
    }
}
// end::start[]

// tag::start[]
@MicronautTest
@Property({ name: "spec.name", value: "VehicleValueSpec" })
export class VehicleWithoutConfigurationSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicleWithoutConfiguration(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Starting V6 Engine", vehicle.start());
        // tag::start[]
    }
}
// end::start[]

// tag::start[]
@MicronautTest
@Property({ name: "spec.name", value: "VehicleValueSpec" })
@Property({ name: "my.engine.description", value: "${DESCRIPTION}" })
@Property({ name: "DESCRIPTION", value: "V8 Engine" })
export class VehicleWithNonEmptyPlaceholderSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicleWithNonEmptyPlaceholder(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        // end::start[]

        Assertions.assertEquals("V8 Engine", vehicle.getEngine().getDescription());
        // tag::start[]
    }
}
// end::start[]

// tag::start[]
@MicronautTest
@Property({ name: "spec.name", value: "VehicleValueSpec" })
@Property({ name: "my.engine.description", value: "${DESCRIPTION}" })
export class VehicleWithEmptyPlaceholderSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicleWithEmptyPlaceholder(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        // end::start[]

        Assertions.assertNull(vehicle.getEngine().getDescription());
        // tag::start[]
    }
}
// end::start[]
