// The module node:async_hooks, written for this run time: a store that a call is run with and that every function
// of the call finds, which is what Node.js keeps in an AsyncLocalStorage. Here the store is an element of the
// propagated context of Micronaut, so it goes where that context goes: across each await of a function the build
// compiled, into a blocking call of Java and back, and into the timers and the promises the run time settles.
// What Node.js has and this module has not throws an error that says so.
const unsupported = (name) => {
    throw new Error("node:async_hooks has no " + name + " in Micronaut: the module is a subset written for the run time, and there is no Node.js");
};

// functions of the run time: what makes a key for a storage, runs a function with a store, finds the store of the
// calling thread, answers the propagated context of the calling thread, and runs a function with one
const newKey = globalThis.__micronautStoreKey;
const runWith = globalThis.__micronautStoreRun;
const stored = globalThis.__micronautStoreGet;
const current = globalThis.__micronautContext;
const runIn = globalThis.__micronautRunIn;

export class AsyncLocalStorage {
    #key = newKey();
    #name;
    #defaultValue;

    constructor(options) {
        this.#name = options?.name === undefined ? "" : String(options.name);
        this.#defaultValue = options?.defaultValue;
    }

    get name() {
        return this.#name;
    }

    // Runs the function with the store, which is there for all the function calls and awaits, and gone after it
    run(store, callback, ...args) {
        return runWith(this.#key, { value: store }, () => callback(...args));
    }

    // Runs the function with no store
    exit(callback, ...args) {
        return runWith(this.#key, { value: undefined, exited: true }, () => callback(...args));
    }

    getStore() {
        const held = stored(this.#key);
        if (held === null || held === undefined) {
            return this.#defaultValue;
        }
        return held.exited ? undefined : held.value;
    }

    enterWith() {
        unsupported("AsyncLocalStorage.enterWith, which sets a store for whatever runs next: a store is set for a function, with run");
    }

    disable() {
        unsupported("AsyncLocalStorage.disable");
    }

    // A function that calls the given one with the context of the call that bound it
    static bind(fn) {
        const kept = current();
        return function (...args) {
            return runIn(kept, () => fn.apply(this, args));
        };
    }

    // A function that runs what it is handed with the context of the call that took the snapshot
    static snapshot() {
        const kept = current();
        return (fn, ...args) => runIn(kept, () => fn(...args));
    }
}

// What a library creates to call a callback later with the context it was created in
export class AsyncResource {
    #kept = current();

    constructor(type) {
        if (typeof type !== "string") {
            throw new TypeError("The \"type\" argument must be of type string. Received " + (type === null ? "null" : typeof type));
        }
        this.type = type;
    }

    runInAsyncScope(fn, thisArg, ...args) {
        return runIn(this.#kept, () => fn.apply(thisArg, args));
    }

    bind(fn, thisArg) {
        const resource = this;
        return function (...args) {
            return resource.runInAsyncScope(fn, thisArg === undefined ? this : thisArg, ...args);
        };
    }

    static bind(fn, type, thisArg) {
        return new AsyncResource(type || fn.name || "bound-anonymous-fn").bind(fn, thisArg);
    }

    emitDestroy() {
        return this;
    }

    asyncId() {
        return 0;
    }

    triggerAsyncId() {
        return 0;
    }
}

// There are no identifiers of asynchronous resources, and nothing calls a hook
export const executionAsyncId = () => 0;
export const triggerAsyncId = () => 0;
export const executionAsyncResource = () => unsupported("executionAsyncResource");
export const createHook = () => unsupported("createHook");

export default { AsyncLocalStorage, AsyncResource, executionAsyncId, triggerAsyncId, executionAsyncResource, createHook };
