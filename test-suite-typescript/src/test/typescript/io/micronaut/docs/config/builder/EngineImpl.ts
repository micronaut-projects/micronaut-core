import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";
import { CrankShaft, CrankShaftBuilder } from "./CrankShaft";
import { Engine } from "./Engine";
import { SparkPlug, SparkPlugBuilder } from "./SparkPlug";

// tag::class[]
export class EngineImpl implements Engine {
    constructor(private readonly manufacturer: string, private readonly cylinders: int,
                private readonly crankShaft: CrankShaft, private readonly sparkPlug: SparkPlug) {
    }

    getCylinders(): int {
        return this.cylinders;
    }

    start(): string {
        return `${this.manufacturer} Engine Starting V${this.cylinders} [rodLength=${(this.crankShaft.rodLength ?? 6).toFixed(1)}, sparkPlug=${this.sparkPlug}]`;
    }

    static builder(): EngineImplBuilder {
        return new EngineImplBuilder();
    }
}

@Introspected
export class EngineImplBuilder {
    manufacturer: string = "Ford";
    cylinders: int = 0;

    withManufacturer(manufacturer: string): EngineImplBuilder {
        this.manufacturer = manufacturer;
        return this;
    }

    withCylinders(cylinders: int): EngineImplBuilder {
        this.cylinders = cylinders;
        return this;
    }

    build(crankShaft: CrankShaftBuilder, sparkPlug: SparkPlugBuilder): EngineImpl {
        return new EngineImpl(this.manufacturer, this.cylinders, crankShaft.build(), sparkPlug.build());
    }
}
// end::class[]
