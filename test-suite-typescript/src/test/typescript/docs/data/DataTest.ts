import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { EngineConfig } from "./engine";
import { EngineConfig as EngineGetters } from "./getters/engine";
import { ShopConfiguration } from "./shop";

// The configuration classes of the page on data classes
@Property({ name: "spec.name", value: "DataTest" })
@Property({ name: "shop.name", value: "Corner Shop" })
@Property({ name: "shop.tags", value: "food,drink" })
@Property({ name: "my.engine.cylinders", value: "8" })
@Property({ name: "my.engine.crank-shaft.rod-length", value: "7.5" })
@MicronautTest
export class DataTest {
    @Inject
    private shop!: ShopConfiguration;

    @Inject
    private engine!: EngineConfig;

    @Inject
    private getters!: EngineGetters;

    @Test
    fieldsAreBoundAndALiteralIsTheDefault(): void {
        Assertions.assertEquals("Corner Shop", this.shop.name);
        Assertions.assertEquals(10, this.shop.limit);
        Assertions.assertEquals("food,drink", this.shop.tags.join());
    }

    @Test
    theConstructorIsGivenTheConfiguration(): void {
        Assertions.assertEquals("Ford", this.engine.manufacturer);
        Assertions.assertEquals(8, this.engine.cylinders);
        Assertions.assertEquals(7.5, this.engine.crankShaft.rodLength);
    }

    @Test
    theFrameworkProvidesTheGetters(): void {
        Assertions.assertEquals("Ford", this.getters.getManufacturer());
        Assertions.assertEquals(8, this.getters.getCylinders());
    }
}
