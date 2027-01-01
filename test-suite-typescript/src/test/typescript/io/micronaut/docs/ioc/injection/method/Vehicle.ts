import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Vehicle {
    private engine!: Engine;

    @Inject // <1>
    initialize(engine: Engine): void {
        this.engine = engine;
    }

    start(): void {
        this.engine.start();
    }
}

@Singleton
export class Engine {
    start(): void {
        console.log("Vrooom!");
    }
}
