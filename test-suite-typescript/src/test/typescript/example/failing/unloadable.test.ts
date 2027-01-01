import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { it } from "vitest";

@MicronautTest
@Property({ name: "example.transactions", value: "true" })
class Unloadable {
}

it("is never collected", () => undefined);

throw new Error("thrown by the file");
