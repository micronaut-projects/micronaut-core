import { Requires } from "java:io.micronaut.context.annotation";
import { Engine } from "../annotationmember/Engine";

// tag::imports[]
import { BeanProvider } from "java:io.micronaut.context";
import { Any } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

@Requires({ property: "spec.name", value: "VehicleAnySpec" })
// tag::clazz[]
@Singleton
export class Vehicle {
    readonly engineProvider: BeanProvider<Engine>;

    constructor(@Any engineProvider: BeanProvider<Engine>) { // <1>
        this.engineProvider = engineProvider;
    }

    start(): void {
        this.engineProvider.ifPresent(engine => engine.start()); // <2>
    }
// end::clazz[]

    // tag::startAll[]
    startAll(): void {
        if (this.engineProvider.isPresent()) { // <1>
            this.engineProvider.stream().forEach((engine: Engine) => engine.start()); // <2>
        }
    }
    // end::startAll[]

// tag::clazz[]
}
// end::clazz[]
