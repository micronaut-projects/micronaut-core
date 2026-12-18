// tag::imports[]
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
// end::imports[]
import type { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleValueSpec" })
// tag::class[]
@Singleton
export class EngineImpl implements Engine {

    @Value("${my.engine.cylinders:6}") // <1>
    protected cylinders!: int;

    @Value("${my.engine.description}")
    protected description!: string | null;

    getCylinders(): int {
        return this.cylinders;
    }

    start(): string { // <2>
        return "Starting V" + this.getCylinders() + " Engine";
    }

    getDescription(): string | null {
        return this.description;
    }

}
// end::class[]
