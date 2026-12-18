import type { int } from "micronaut";
import { CylinderProvider } from "./CylinderProvider";

// tag::class[]
export abstract class Engine<T extends CylinderProvider> { // <1>
    getCylinders(): int {
        return this.getCylinderProvider().getCylinders();
    }

    start(): string {
        return "Starting " + this.getCylinderProvider().constructor.name;
    }

    abstract getCylinderProvider(): T;
}
// end::class[]
