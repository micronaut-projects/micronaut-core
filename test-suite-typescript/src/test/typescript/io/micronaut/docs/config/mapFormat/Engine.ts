import type { int } from "micronaut";

export interface Engine {
    start(): string;

    getSensors(): Map<int, string>;
}
