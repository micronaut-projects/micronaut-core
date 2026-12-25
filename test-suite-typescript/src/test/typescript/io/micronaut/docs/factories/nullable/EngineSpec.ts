import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine } from "./Engine";

@MicronautTest
@Property({ name: "engines.subaru.cylinders", value: "4" })
@Property({ name: "engines.ford.cylinders", value: "8" })
@Property({ name: "engines.ford.enabled", value: "false" })
@Property({ name: "engines.lamborghini.cylinders", value: "12" })
export class EngineSpec {
    @Inject
    private engines!: Engine[];

    @Test
    testEngineNull(): void {
        Assertions.assertEquals(2, this.engines.length, "There are 2 engines");
        const totalCylinders = this.engines.reduce((sum, engine) => sum + (engine.getCylinders() ?? 0), 0);
        Assertions.assertEquals(16, totalCylinders, "Subaru + Lamborghini equals 16 cylinders");
    }
}
