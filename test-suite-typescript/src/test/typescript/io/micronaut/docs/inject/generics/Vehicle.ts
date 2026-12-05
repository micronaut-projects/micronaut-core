import { Requires } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";
import { V6 } from "./V6";
import { V8 } from "./V8";

@Requires({ property: "spec.name", value: "VehicleGenericsSpec" })
@Singleton
export class Vehicle {
    private readonly engine: Engine<V8>;

    @Inject
    v6Engines!: Engine<V6>[];

    private anotherV8!: Engine<V8>;

    // tag::constructor[]
    constructor(engine: Engine<V8>) {
        this.engine = engine;
    }
    // end::constructor[]

    start(): string {
        return this.engine.start();
    }

    @Inject
    setAnotherV8(anotherV8: Engine<V8>): void {
        this.anotherV8 = anotherV8;
    }

    getAnotherV8(): Engine<V8> {
        return this.anotherV8;
    }

    getEngine(): Engine<V8> {
        return this.engine;
    }
}
