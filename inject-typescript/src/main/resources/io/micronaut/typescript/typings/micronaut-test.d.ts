// What a test written against Vitest asks the application for. The declarations of `vitest` are those of the
// package the project installs.
declare module "micronaut/test" {
    import type { TestAPI } from "vitest";

    /**
     * Returns a bean of the application the test runs in: for a class written in TypeScript, the object the bean
     * has on the event loop of the test.
     */
    export function inject<T>(type: abstract new (...args: any[]) => T): T;
    /**
     * Returns a Java bean by its type. A Java interface is declared as a value that constructs nothing, so its
     * type is named: `inject<ApplicationContext>(ApplicationContext)`.
     */
    export function inject<T>(type: object): T;

    /** Vitest's `test`, with `inject` among what a test can ask for by name. */
    export const test: TestAPI<{ inject: typeof inject }>;
    export const it: typeof test;
}
