import { Requires } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { expect, it } from "vitest";

@MicronautTest
@Requires({ property: "example.not.set" })
@Requires({ property: "example.not.set.either" })
class UnmetTests {
}

it("does not run where the class that configures the file requires what there is not", () => {
    expect.unreachable("The file is skipped");
});
