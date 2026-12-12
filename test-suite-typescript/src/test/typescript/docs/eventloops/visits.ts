import { Requires } from "java:io.micronaut.context.annotation";
// tag::visits[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";

// end::visits[]
@Requires({ property: "spec.name", value: "EventLoopsTest" })
// tag::visits[]
@Singleton
@OneObject
export class Visits {
    private count = 0;

    visit(): number {
        return ++this.count;
    }
}
// end::visits[]
