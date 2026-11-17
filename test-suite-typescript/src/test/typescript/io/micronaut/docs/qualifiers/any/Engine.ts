import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

// Stands in for the Engine, V6Engine and V8Engine of io.micronaut.docs.qualifiers.annotationmember, which the Java
// example imports: import those in Vehicle.ts and VehicleSpec.ts instead, and delete this file, once they are ported.
export interface Engine {
    getCylinders(): int;
    start(): string;
}

@Singleton
export class V6Engine implements Engine {
    getCylinders(): int {
        return 6;
    }

    start(): string {
        return "Starting V6";
    }
}

@Singleton
export class V8Engine implements Engine {
    getCylinders(): int {
        return 8;
    }

    start(): string {
        return "Starting V8";
    }
}
