import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine } from "./Engine";

@MicronautTest
@Property({ name: "spec.name", value: "VehicleConfigPropertySpec" })
@Property({ name: "my.engine.cylinders", value: "8" })
@Property({ name: "my.engine.manufacturer", value: "Honda" })
export class EngineSpec {
    @Inject
    private ctx!: ApplicationContext;

    @Test
    testStartVehicleWithConfiguration(): void {
        const engine = this.ctx.getBean(Engine);

        Assertions.assertEquals("Honda", engine.getManufacturer());
        Assertions.assertEquals(8, engine.getCylinders());
    }
}
