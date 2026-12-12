import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { DependencyInjectionException } from "java:io.micronaut.context.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

// Java starts a context with other properties in each test. A test of TypeScript is given its context, so there is
// one test class for each set of properties.

// tag::start[]
@MicronautTest
@Property({ name: "spec.name", value: "VehicleImmutableSpec" })
@Property({ name: "my.engine.cylinders", value: "8" })
@Property({ name: "my.engine.crank-shaft.rod-length", value: "7.0" })
export class VehicleSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartVehicle(): void {
        const vehicle = this.applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Ford Engine Starting V8 [rodLength=7.0]", vehicle.start());
        // tag::start[]
    }
}
// end::start[]

@MicronautTest
@Property({ name: "spec.name", value: "VehicleImmutableSpec" })
@Property({ name: "my.engine.cylinders", value: "-10" })
@Property({ name: "my.engine.crank-shaft.rod-length", value: "7.0" })
export class VehicleWithInvalidValueSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStartWithInvalidValue(): void {
        let failure: DependencyInjectionException | null = null;
        try {
            this.applicationContext.getBean(Vehicle);
        } catch (e) {
            if (!(e instanceof DependencyInjectionException)) {
                throw e;
            }
            failure = e;
        }
        if (failure === null) {
            Assertions.fail("Should have failed with a validation error");
        } else {
            Assertions.assertTrue(failure.getCause().getMessage().includes(
                    "EngineConfig.cylinders - must be greater than or equal to 1"));
        }
    }
}
