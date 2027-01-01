import { Property } from "java:io.micronaut.context.annotation";
import { ApplicationContext } from "java:io.micronaut.context";
import { String as JavaString } from "java:java.lang";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { expect, it } from "vitest";
import { inject } from "micronaut/test";
import { BookLimits } from "./limits";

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

it("is given a bean the framework implements, which has no object of its own in TypeScript", () => {
    // an abstract class the configuration is bound to is an interface to Java, and its bean a Java object
    const limits = inject(BookLimits);
    expect(limits.getLimit()).toBe(5);
    // and the application context is asked for it by the class as well
    expect(inject(ApplicationContext).getBean(BookLimits).getLimit()).toBe(5);
});
