// tag::imports[]
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "VehicleConfigPropertySpec" })
// tag::class[]
@Singleton
export class Engine {

    @Property({ name: "my.engine.cylinders" }) // <1>
    protected cylinders!: int; // <2>

    private manufacturer!: string;

    getCylinders(): int {
        return this.cylinders;
    }

    getManufacturer(): string {
        return this.manufacturer;
    }

    @Inject
    setManufacturer(@Property({ name: "my.engine.manufacturer" }) manufacturer: string): void { // <3>
        this.manufacturer = manufacturer;
    }

}
// end::class[]
