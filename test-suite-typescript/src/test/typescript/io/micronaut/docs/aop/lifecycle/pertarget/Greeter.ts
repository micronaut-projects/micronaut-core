import { Refreshable } from "java:io.micronaut.runtime.context.scope";
import { Audited } from "./Audited";

@Refreshable
@Audited
export class Greeter {

    greet(name: string): string {
        return "Hello " + name;
    }

    farewell(name: string): string {
        return "Goodbye " + name;
    }
}
