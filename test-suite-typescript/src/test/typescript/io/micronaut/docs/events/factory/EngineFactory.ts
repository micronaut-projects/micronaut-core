import { Factory } from "java:io.micronaut.context.annotation";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";
import { V8Engine } from "./V8Engine";

// tag::class[]
@Factory
export class EngineFactory {

    private engine!: V8Engine;
    private rodLength = 5.7;

    @PostConstruct
    initialize(): void {
        this.engine = new V8Engine(this.rodLength); // <2>
    }

    @Singleton
    v8Engine(): Engine {
        return this.engine; // <3>
    }

    setRodLength(rodLength: number): void {
        this.rodLength = rodLength;
    }
}
// end::class[]
