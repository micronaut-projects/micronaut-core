import { ApplicationContext } from "java:io.micronaut.context";
import { BeanInstantiationException } from "java:io.micronaut.context.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest
export class VehicleSpec {
    @Test
    testStartVehicle(): void {
        // tag::start[]
        const applicationContext = ApplicationContext.run(JavaMap.of(
            "spec.name", "VehicleItfceSpec",
            "my.engine.cylinders", "8",
            "my.engine.crank-shaft.rod-length", "7.0"
        ));

        const vehicle = applicationContext.getBean(Vehicle);
        console.log(vehicle.start());
        // end::start[]

        Assertions.assertEquals("Ford Engine Starting V8 [rodLength=7.0]", vehicle.start());
        applicationContext.close();
    }

    @Test
    testStartWithInvalidValue(): void {
        let applicationContext: ApplicationContext | null = null;
        try {
            applicationContext = ApplicationContext.run(JavaMap.of(
                "spec.name", "VehicleItfceSpec",
                "my.engine.cylinders", "-10",
                "my.engine.crank-shaft.rod-length", "7.0"
            ));
            applicationContext.getBean(Vehicle);
            Assertions.fail("Should have failed with a validation error");
        } catch (e) {
            if (!(e instanceof BeanInstantiationException)) {
                throw e;
            }
            applicationContext?.close();
            Assertions.assertTrue(e.getMessage()!.includes("EngineConfig.getCylinders - must be greater than or equal to 1"), e.getMessage()!);
        }
    }
}
