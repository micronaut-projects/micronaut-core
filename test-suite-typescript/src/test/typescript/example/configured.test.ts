import { Property } from "java:io.micronaut.context.annotation";
import { ApplicationContext } from "java:io.micronaut.context";
import { String as JavaString } from "java:java.lang";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { expect, it } from "vitest";
import { inject } from "micronaut/test";

// tag::configuration[]
@MicronautTest({ environments: ["books"], startApplication: false })
@Property({ name: "books.shelf", value: "three" })
@Property({ name: "books.limit", value: "5" })
class ConfiguredTests { // <1>
}

it("runs in the application its file configures", () => {
    const context = inject(ApplicationContext);
    expect(context.getProperty("books.shelf", JavaString).orElse(null)).toBe("three");
    // end::configuration[]
    expect(context.getProperty("books.limit", JavaString).orElse(null)).toBe("5");
    expect(context.getEnvironment().getActiveNames().contains("books")).toBe(true);
    expect(context.getEnvironment().getActiveNames().contains("test")).toBe(true);
    // tag::configuration[]
});
// end::configuration[]
