import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Vehicle {
    private readonly engine: Engine;

    constructor(engine: Engine | null) { // <1>
        this.engine = engine !== null ? engine : Engine.create(6); // <2>
    }

    start(): void {
        this.engine.start();
    }

    getEngine(): Engine {
        return this.engine;
    }
}

export class Engine {
    constructor(readonly cylinders: int) {
    }

    static create(cylinders: int): Engine {
        return new Engine(cylinders);
    }

    start(): void {
        console.log("Vrooom! " + this.cylinders);
    }
}
