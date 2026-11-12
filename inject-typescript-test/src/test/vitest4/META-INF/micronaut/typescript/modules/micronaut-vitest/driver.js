// Runs test files with the runner Vitest 4 publishes as a package of its own. Java starts it on an event loop and
// reads the report when the promise settles.
import "./platform.js";
import { startTests } from "@vitest/runner";
import { configuration, reportOf } from "./report.js";

export class Driver {
    static async run(files, beans) {
        // what `inject` of micronaut/test asks, a module the test files import
        globalThis.__micronautTestBeans = beans;
        const runner = {
            config: configuration(),
            importFile(filepath) {
                return import(filepath);
            }
        };
        return reportOf(await startTests(JSON.parse(files), runner));
    }
}
