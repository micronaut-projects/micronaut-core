import { Creator } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Vehicle {
    constructor(private readonly engine: Engine) { // <1>
    }

    // a class has one constructor: another way to create a vehicle is a static method
    static create(): Vehicle {
        return new Vehicle(Engine.create(6));
    }

    start(): string {
        return this.engine.start();
    }
}

@Singleton
export class Engine {
    constructor(readonly cylinders: int) {
    }

    @Creator // <2>
    static getDefault(): Engine {
        return new Engine(8);
    }

    static create(cylinders: int): Engine {
        return new Engine(cylinders);
    }

    start(): string {
        return "Vrooom! " + this.cylinders;
    }
}
