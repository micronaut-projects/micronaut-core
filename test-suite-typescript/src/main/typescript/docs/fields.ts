import { Inject, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import { Greeter } from "../example/greeter";

// tag::fields[]
@Singleton
export class Reception {
    @Inject
    private greeter!: Greeter; // <1>

    @Value("${reception.sign:Welcome}")
    private readonly sign!: string; // <2>

    private received = 0; // <3>

    receive(name: string): string {
        this.received++;
        return `${this.sign}. ${this.greeter.greet(name)}`;
    }
}
// end::fields[]
