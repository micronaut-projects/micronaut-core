// The module node:events, written for this run time: an emitter of events that calls its listeners in the order
// they were added, as the one of Node.js does. What Node.js has and this module has not throws an error that says so.
const unsupported = (name) => {
    throw new Error("node:events has no " + name + " in Micronaut: the module is a subset written for the run time, and there is no Node.js");
};

export const errorMonitor = Symbol("events.errorMonitor");
export let defaultMaxListeners = 10;

const LISTENERS = Symbol("listeners");
const MAX = Symbol("maxListeners");
const WARNED = Symbol("warned");

const check = (listener) => {
    if (typeof listener !== "function") {
        throw new TypeError("The \"listener\" argument must be of type function. Received " + (listener === null ? "null" : typeof listener));
    }
};

const table = (emitter) => {
    if (!Object.hasOwn(emitter, LISTENERS)) {
        Object.defineProperty(emitter, LISTENERS, { value: new Map(), writable: true, configurable: true });
    }
    return emitter[LISTENERS];
};

const add = (emitter, name, listener, first, once) => {
    check(listener);
    const listeners = table(emitter);
    if (listeners.has("newListener")) {
        emitter.emit("newListener", name, listener);
    }
    const entry = once ? { listener, once: true, fired: false } : { listener, once: false };
    const registered = listeners.get(name) ?? [];
    // a new array, so that an emit that is under way calls the listeners it began with
    listeners.set(name, first ? [entry, ...registered] : [...registered, entry]);
    const most = emitter.getMaxListeners();
    if (most > 0 && registered.length + 1 > most && !emitter[WARNED]?.has(name)) {
        if (!Object.hasOwn(emitter, WARNED)) {
            Object.defineProperty(emitter, WARNED, { value: new Set(), configurable: true });
        }
        emitter[WARNED].add(name);
        console.warn("MaxListenersExceededWarning: Possible EventEmitter memory leak detected. " + (registered.length + 1) + " " + String(name)
            + " listeners added to " + (emitter.constructor?.name ?? "EventEmitter") + ". Use emitter.setMaxListeners() to increase limit");
    }
    return emitter;
};

// A function and no class, so that a constructor written before classes can call it: EventEmitter.call(this)
export function EventEmitter(options = undefined) {
    if (options?.captureRejections) {
        unsupported("captureRejections");
    }
    table(this);
}

Object.defineProperties(EventEmitter, {
    defaultMaxListeners: {
        get: () => defaultMaxListeners,
        set: (count) => {
            defaultMaxListeners = limit(count);
        },
        enumerable: true
    },
    errorMonitor: { value: errorMonitor, enumerable: true }
});

const methods = {
    addListener(name, listener) {
        return add(this, name, listener, false, false);
    },

    on(name, listener) {
        return add(this, name, listener, false, false);
    },

    prependListener(name, listener) {
        return add(this, name, listener, true, false);
    },

    once(name, listener) {
        return add(this, name, listener, false, true);
    },

    prependOnceListener(name, listener) {
        return add(this, name, listener, true, true);
    },

    removeListener(name, listener) {
        check(listener);
        const listeners = table(this);
        const registered = listeners.get(name);
        if (registered === undefined) {
            return this;
        }
        // the one added last, as Node.js removes it
        const entry = registered.findLast((each) => each.listener === listener);
        if (entry !== undefined) {
            remove(this, name, entry);
        }
        return this;
    },

    off(name, listener) {
        return this.removeListener(name, listener);
    },

    removeAllListeners(name = undefined) {
        const listeners = table(this);
        if (arguments.length === 0) {
            for (const key of [...listeners.keys()]) {
                if (key !== "removeListener") {
                    this.removeAllListeners(key);
                }
            }
            if (listeners.has("removeListener")) {
                this.removeAllListeners("removeListener");
            }
            return this;
        }
        const registered = listeners.get(name) ?? [];
        listeners.delete(name);
        if (name !== "removeListener" && listeners.has("removeListener")) {
            for (const entry of registered.toReversed()) {
                this.emit("removeListener", name, entry.listener);
            }
        }
        return this;
    },

    emit(name, ...args) {
        const listeners = table(this);
        if (name === "error") {
            const monitors = listeners.get(errorMonitor);
            if (monitors !== undefined) {
                call(this, errorMonitor, monitors, args);
            }
        }
        const registered = listeners.get(name);
        if (registered === undefined) {
            if (name === "error") {
                const error = args[0];
                if (error instanceof Error) {
                    throw error;
                }
                throw Object.assign(new Error("Unhandled error. (" + String(error) + ")"), { code: "ERR_UNHANDLED_ERROR", context: error });
            }
            return false;
        }
        call(this, name, registered, args);
        return true;
    },

    listenerCount(name, listener = undefined) {
        const registered = table(this).get(name) ?? [];
        return listener === undefined ? registered.length : registered.filter((entry) => entry.listener === listener).length;
    },

    listeners(name) {
        return (table(this).get(name) ?? []).map((entry) => entry.listener);
    },

    rawListeners(name) {
        return (table(this).get(name) ?? []).map((entry) => {
            if (!entry.once) {
                return entry.listener;
            }
            // what Node.js hands out for a listener added with once: a function that removes it and calls it
            const wrapper = (...args) => {
                remove(this, name, entry);
                return entry.listener.apply(this, args);
            };
            wrapper.listener = entry.listener;
            return wrapper;
        });
    },

    eventNames() {
        return [...table(this).keys()];
    },

    setMaxListeners(count) {
        Object.defineProperty(this, MAX, { value: limit(count), writable: true, configurable: true });
        return this;
    },

    getMaxListeners() {
        return this[MAX] ?? defaultMaxListeners;
    }
};

for (const name of Object.keys(methods)) {
    Object.defineProperty(EventEmitter.prototype, name, { value: methods[name], writable: true, configurable: true, enumerable: false });
}

const limit = (count) => {
    if (typeof count !== "number" || count < 0 || Number.isNaN(count)) {
        throw new RangeError("The value of \"n\" is out of range. It must be a non-negative number. Received " + String(count));
    }
    return count;
};

const call = (emitter, name, registered, args) => {
    for (const entry of registered) {
        if (entry.once) {
            if (entry.fired) {
                continue;
            }
            entry.fired = true;
            // the entry that fires, and not the one added last with the same function, which may be one added with on
            remove(emitter, name, entry);
        }
        entry.listener.apply(emitter, args);
    }
};

// Takes an entry out of the listeners of an event, and tells the listeners of removeListener
const remove = (emitter, name, entry) => {
    const listeners = table(emitter);
    const registered = listeners.get(name);
    const at = registered === undefined ? -1 : registered.indexOf(entry);
    if (at < 0) {
        return;
    }
    if (registered.length === 1) {
        listeners.delete(name);
    } else {
        listeners.set(name, registered.filter((ignored, index) => index !== at));
    }
    if (listeners.has("removeListener")) {
        emitter.emit("removeListener", name, entry.listener);
    }
};

// A promise of the arguments an event is next emitted with, which an "error" event rejects
export const once = (emitter, name, options = undefined) => new Promise((resolve, reject) => {
    const signal = options?.signal;
    if (signal?.aborted) {
        reject(aborted(signal));
        return;
    }
    if (typeof emitter?.addEventListener === "function" && typeof emitter.on !== "function") {
        // a target of events of the web
        const heard = (event) => {
            signal?.removeEventListener("abort", stop);
            resolve([event]);
        };
        const stop = () => {
            emitter.removeEventListener(name, heard);
            reject(aborted(signal));
        };
        emitter.addEventListener(name, heard, { once: true });
        signal?.addEventListener("abort", stop, { once: true });
        return;
    }
    const heard = (...args) => {
        emitter.removeListener("error", failed);
        signal?.removeEventListener("abort", stop);
        resolve(args);
    };
    const failed = (error) => {
        emitter.removeListener(name, heard);
        signal?.removeEventListener("abort", stop);
        reject(error);
    };
    const stop = () => {
        emitter.removeListener(name, heard);
        emitter.removeListener("error", failed);
        reject(aborted(signal));
    };
    emitter.once(name, heard);
    if (name !== "error") {
        emitter.once("error", failed);
    }
    signal?.addEventListener("abort", stop, { once: true });
});

const aborted = (signal) => Object.assign(new Error("The operation was aborted", { cause: signal.reason }), { name: "AbortError", code: "ABORT_ERR" });

export const on = () => unsupported("on(emitter, eventName), the iterator of events");
export const addAbortListener = () => unsupported("addAbortListener");
export const getMaxListeners = (emitter) => emitter.getMaxListeners();
export const getEventListeners = (emitter, name) => {
    if (typeof emitter?.listeners !== "function") {
        unsupported("getEventListeners of an EventTarget");
    }
    return emitter.listeners(name);
};
export const listenerCount = (emitter, name) => emitter.listenerCount(name);
export const setMaxListeners = (count, ...emitters) => {
    if (emitters.length === 0) {
        defaultMaxListeners = limit(count);
    }
    emitters.forEach((emitter) => emitter.setMaxListeners(count));
};

// what require("events") gives: the class, with the rest of the module on it
Object.assign(EventEmitter, { EventEmitter, once, on, addAbortListener, getEventListeners, getMaxListeners, listenerCount, setMaxListeners });
EventEmitter.usingDomains = false;

export default EventEmitter;
