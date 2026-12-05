// What vi.mock and its companions reach. Vitest looks for a mocker as the global __vitest_mocker__: on Node a pool
// puts one there that evaluates the modules itself, through Vite. Here the modules are those the engine loads, so a
// mocked module is one the module file system gives the event loop of the test in the place of the module: a module
// that exports what the factory returned, or what Vitest's own automocker made of the module itself.
//
// The build has a test file that calls vi.mock import what it imports after those calls, and wait for
// resolveMocks() before: a factory is called then, since what it returns is what the module that stands in exports,
// by name. Another event loop of the application is given the module itself.
//
// The engine keeps a module it has evaluated for as long as the loop lives, one that stands in as well. So what such
// a module exports are bindings the mocker sets: to what a test file mocks the module with, and once the file has run
// to what the module itself exports, so that the files that run next on the loop and its beans are given the module
// itself, or what another file mocks it with.
import { mockObject } from "@vitest/mocker";
import { createMockInstance } from "/node_modules/vitest/dist/spy.js";

// the constructors Vitest's automocker tells the kinds of values by
const primitives = { Object, Error, Function, RegExp, Symbol: globalThis.Symbol, Array, Map };

// What each module that stands in exports, by the path of the module it stands in for, and once the engine has
// evaluated it the function that sets its bindings. They outlive a run, as the modules of the loop do.
const bound = new Map();
Object.defineProperty(globalThis, "__micronaut_stand_ins__", {
    configurable: true,
    value: {
        // what a module that stands in calls as the engine evaluates it, with the function that sets its bindings
        bind(path, set) {
            const standIn = bound.get(path) ?? { exports: {} };
            standIn.set = set;
            bound.set(path, standIn);
            set(standIn.exports);
        }
    }
});

// The module that stands in the place of another: it exports, by the names the mock has, bindings that are set to
// what the mocker holds for the path. Every name is exported as a string, so that one that is a reserved word, such
// as delete, is a name too, and the names the module declares for itself are none of those it exports.
function standInSource(path, names) {
    const lines = [];
    const setters = [];
    names.forEach((name, index) => {
        const local = `__micronautExport${index}`;
        lines.push(`let ${local};`, `export { ${local} as ${name === "default" ? "default" : JSON.stringify(name)} };`);
        setters.push(`    ${local} = __micronautExports[${JSON.stringify(name)}];`);
    });
    lines.push(`globalThis.__micronaut_stand_ins__.bind(${JSON.stringify(path)}, (__micronautExports) => {`, ...setters, "});");
    return lines.join("\n") + "\n";
}

// modules is what Java gives: resolve(importer, specifier), actual(path), standIn(path, source) and remove(path).
// What is returned takes away, once the run has ended, what the run put in the place of modules.
export function installMocker(modules) {
    // what vi.mock was called with, by the path of the module, until resolveMocks() puts it in place
    const queued = new Map();
    // what stands in the place of each module
    const standIns = new Map();
    // the modules the run put something in the place of
    const placed = new Set();
    // Vitest reads who calls vi.mock from the stack; where it cannot, it is the test file that is being collected
    const importing = (importer) => {
        const file = typeof importer === "string" ? importer.replace(/^file:\/\//, "") : "";
        return file.startsWith("/") ? file : globalThis.__vitest_worker__.filepath;
    };
    const pathOf = (path, importer) => String(modules.resolve(importing(importer), String(path)));
    const actual = (path) => import(String(modules.actual(path)));
    const automock = (module, behavior) => mockObject({ globalConstructors: primitives, createMockInstance, type: behavior }, module, Object.create(Object.prototype));
    // Vitest hands a factory what imports the module itself, as importOriginal, as it queues the mock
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
    // Sets what a module that stands in exports: the engine has it already where an earlier file mocked the module
    // on the loop, and it keeps the names it was evaluated with. So it exports the names of the module itself too,
    // those a factory left out: what a later file imports of the module, or what it is set back to, has a name there.
    const place = async (path, exports) => {
        placed.add(path);
        const standIn = bound.get(path);
        if (standIn?.set) {
            standIn.exports = exports;
            standIn.set(exports);
        } else {
            let names = Object.keys(exports);
            try {
                names = [...new Set([...names, ...Object.keys(await actual(path))])];
            } catch {
                // a module that cannot be imported has the names of the mock alone
            }
            bound.set(path, { exports });
            modules.standIn(path, standInSource(path, names));
        }
    };
    // The module itself, in the place of what stood in for it: the module file system gives the module itself again,
    // and a module that stands in that the engine has evaluated exports what the module itself does
    const unplace = async (path) => {
        modules.remove(path);
        const standIn = bound.get(path);
        if (!standIn?.set) {
            bound.delete(path);
            return;
        }
        let exports;
        try {
            exports = await actual(path);
        } catch {
            exports = {};
        }
        standIn.exports = exports;
        standIn.set(exports);
    };
    const mocker = {
        queueMock(path, importer, factory) {
            queued.set(pathOf(path, importer), { raw: String(path), mock: factory });
        },
        async queueUnmock(path, importer) {
            const module = pathOf(path, importer);
            queued.delete(module);
            if (standIns.delete(module)) {
                placed.delete(module);
                await unplace(module);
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
        async resolveMocks() {
            for (const [path, { raw, mock }] of [...queued]) {
                queued.delete(path);
                const exports = await resolve(path, raw, mock);
                standIns.set(path, exports);
                await place(path, exports);
            }
        }
    };
    Object.defineProperty(globalThis, "__vitest_mocker__", { value: mocker, configurable: true, writable: true });
    return {
        async restore() {
            queued.clear();
            standIns.clear();
            for (const path of [...placed]) {
                placed.delete(path);
                await unplace(path);
            }
        }
    };
}
