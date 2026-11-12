// What a test asks the application for. `inject` hands over a bean by its class; `test` is Vitest's own, extended
// with the same function as a fixture. The module is first imported by a test file, while Vitest collects it: a
// test cannot be extended before the runner has a file to collect.
import { test as base } from "@vitest/runner";

export function inject(type) {
    const beans = globalThis.__micronautTestBeans;
    if (!beans) {
        throw new Error("This test runs without an application: nothing is bound to give it beans");
    }
    return beans(type);
}

export const test = base.extend({
    inject: async ({}, use) => {
        await use(inject);
    }
});
export const it = test;
