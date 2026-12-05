import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Vehicle } from "./Vehicle";

@MicronautTest({ startApplication: false })
export class NullableInjectTest {
    @Test
    testVehicle(vehicle: Vehicle): void {
        Assertions.assertEquals(6, vehicle.getEngine().cylinders);
    }
}
