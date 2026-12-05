import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Vehicle {
    @Inject engine!: Engine; // <1>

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
