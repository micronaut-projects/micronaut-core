// What vi.mock and its companions reach. Vitest looks for a mocker as the global __vitest_mocker__: on Node a pool
// puts one there that evaluates the modules itself, through Vite. Here the modules are those the engine loads, so a
// mocked module is one the module file system gives the event loop of the test in the place of the module: a module
// that exports what the factory returned, or what Vitest's own automocker made of the module itself.
//
// The build has a test file that calls vi.mock import what it imports after those calls, and wait for
// resolveMocks() before: a factory is called then, since what it returns is what the module that stands in exports,
// by name. Another event loop of the application is given the module itself.
import { mockObject } from "@vitest/mocker";
import { createMockInstance } from "/node_modules/vitest/dist/spy.js";

// the constructors Vitest's automocker tells the kinds of values by
const primitives = { Object, Error, Function, RegExp, Symbol: globalThis.Symbol, Array, Map };
const IDENTIFIER = /^[A-Za-z_$][\w$]*$/;

// The module that stands in the place of another: it exports, by the names the mock has, what the mocker of the
// context that imports it holds for the path
function standInSource(path, names) {
    const lines = [`const __standIn = globalThis.__vitest_mocker__.standIn(${JSON.stringify(path)});`];
    names.forEach((name, index) => {
        if (name === "default") {
            lines.push("export default __standIn.default;");
        } else if (IDENTIFIER.test(name)) {
            lines.push(`export const ${name} = __standIn[${JSON.stringify(name)}];`);
        } else {
            lines.push(`const __${index} = __standIn[${JSON.stringify(name)}];`, `export { __${index} as ${JSON.stringify(name)} };`);
        }
    });
    return lines.join("\n") + "\n";
}

// modules is what Java gives: resolve(importer, specifier), actual(path), standIn(path, source) and remove(path)
export function installMocker(modules) {
    // what vi.mock was called with, by the path of the module, until resolveMocks() puts it in place
    const queued = new Map();
    // what stands in the place of each module
    const standIns = new Map();
    // Vitest reads who calls vi.mock from the stack; where it cannot, it is the test file that is being collected
    const importing = (importer) => {
        const file = typeof importer === "string" ? importer.replace(/^file:\/\//, "") : "";
        return file.startsWith("/") ? file : globalThis.__vitest_worker__.filepath;
    };
    const pathOf = (path, importer) => String(modules.resolve(importing(importer), String(path)));
    const actual = (path) => import(String(modules.actual(path)));
    const automock = (module, behavior) => mockObject({ globalConstructors: primitives, createMockInstance, type: behavior }, module, Object.create(Object.prototype));
    const resolve = async (path, raw, mock) => {
        if (typeof mock === "function") {
            const exports = await mock();
            if (exports === null || typeof exports !== "object" || Array.isArray(exports)) {
                throw new TypeError(`[vitest] vi.mock("${raw}", factory?: () => unknown) is not returning an object. Did you mean to return an object with a "default" key?`);
            }
            return exports;
        }
        return automock(await actual(path), mock && mock.spy ? "autospy" : "automock");
    };
    const mocker = {
        queueMock(path, importer, factory) {
            queued.set(pathOf(path, importer), { raw: String(path), mock: factory });
        },
        queueUnmock(path, importer) {
            const module = pathOf(path, importer);
            queued.delete(module);
            if (standIns.delete(module)) {
                modules.remove(module);
            }
        },
        importActual(path, importer) {
            return actual(pathOf(path, importer));
        },
        async importMock(path, importer) {
            const module = pathOf(path, importer);
            if (standIns.has(module)) {
                return standIns.get(module);
            }
            const waiting = queued.get(module);
            return waiting ? resolve(module, waiting.raw, waiting.mock) : automock(await actual(module), "automock");
        },
        mockObject(object, mockExportsOrType, type) {
            const typed = mockExportsOrType === "automock" || mockExportsOrType === "autospy";
            return mockObject({ globalConstructors: primitives, createMockInstance, type: (typed ? mockExportsOrType : type) ?? "automock" }, object,
                typed ? undefined : mockExportsOrType);
        },
        getMockContext() {
            return { callstack: null };
        },
        standIn(path) {
            return standIns.get(path);
        },
        async resolveMocks() {
            for (const [path, { raw, mock }] of [...queued]) {
                queued.delete(path);
                const exports = await resolve(path, raw, mock);
                standIns.set(path, exports);
                modules.standIn(path, standInSource(path, Object.keys(exports)));
            }
        }
    };
    Object.defineProperty(globalThis, "__vitest_mocker__", { value: mocker, configurable: true, writable: true });
}
