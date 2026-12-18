import type { int } from "micronaut";

export interface Engine {
    getCylinders(): int;

    start(): string;

    getDescription(): string | null;
}
