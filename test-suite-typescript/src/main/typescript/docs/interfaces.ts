import { Singleton } from "java:jakarta.inject";
import { Function } from "java:java.util.function";

// tag::merged[]
export interface Upper extends Function<string, string> { // <1>
}

@Singleton
export class Upper {
    apply(value: string): string {
        return value.toUpperCase();
    }

    loud(): Function<string, string> {
        return this.andThen<string>(value => `${value}!`); // <2>
    }
}
// end::merged[]
