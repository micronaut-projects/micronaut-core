// The web APIs Vitest's packages use that GraalJS does not have: events, which the assertion library announces its
// plugins with, and the signal a test is told of its timeout by. Each is defined only where it is missing, and only
// as far as those packages go.
if (typeof globalThis.Event === "undefined") {
    globalThis.Event = class Event {
        constructor(type, init = {}) {
            this.type = String(type);
            this.bubbles = Boolean(init.bubbles);
            this.cancelable = Boolean(init.cancelable);
            this.defaultPrevented = false;
            this.target = null;
            this.currentTarget = null;
            this.timeStamp = Date.now();
        }

        preventDefault() {
            if (this.cancelable) {
                this.defaultPrevented = true;
            }
        }

        stopPropagation() {
        }

        stopImmediatePropagation() {
            this.stopped = true;
        }
    };
}

if (typeof globalThis.EventTarget === "undefined") {
    globalThis.EventTarget = class EventTarget {
        #listeners = new Map();

        addEventListener(type, listener, options) {
            if (!listener) {
                return;
            }
            const registered = this.#listeners.get(type) || [];
            if (!registered.some((entry) => entry.listener === listener)) {
                registered.push({ listener, once: Boolean(options && options.once) });
                this.#listeners.set(type, registered);
            }
        }

        removeEventListener(type, listener) {
            const registered = this.#listeners.get(type) || [];
            this.#listeners.set(type, registered.filter((entry) => entry.listener !== listener));
        }

        dispatchEvent(event) {
            event.target = this;
            event.currentTarget = this;
            for (const entry of [...(this.#listeners.get(event.type) || [])]) {
                if (entry.once) {
                    this.removeEventListener(event.type, entry.listener);
                }
                if (typeof entry.listener === "function") {
                    entry.listener.call(this, event);
                } else {
                    entry.listener.handleEvent(event);
                }
                if (event.stopped) {
                    break;
                }
            }
            return !event.defaultPrevented;
        }
    };
}

if (typeof globalThis.AbortController === "undefined") {
    const aborted = (reason) => {
        if (reason !== undefined) {
            return reason;
        }
        const error = new Error("This operation was aborted");
        error.name = "AbortError";
        return error;
    };

    globalThis.AbortSignal = class AbortSignal extends EventTarget {
        aborted = false;
        reason = undefined;
        onabort = null;

        throwIfAborted() {
            if (this.aborted) {
                throw this.reason;
            }
        }

        static abort(reason) {
            const signal = new AbortSignal();
            signal.aborted = true;
            signal.reason = aborted(reason);
            return signal;
        }
    };

    globalThis.AbortController = class AbortController {
        signal = new AbortSignal();

        abort(reason) {
            const signal = this.signal;
            if (signal.aborted) {
                return;
            }
            signal.aborted = true;
            signal.reason = aborted(reason);
            const event = new Event("abort");
            if (typeof signal.onabort === "function") {
                signal.onabort(event);
            }
            signal.dispatchEvent(event);
        }
    };
}

// Vitest 4 falls back to the clock where there is no `performance`; a library the vitest module of version 5 loads
// does not. The time is the clock's, in whole milliseconds.
if (typeof globalThis.performance === "undefined") {
    const origin = Date.now();
    globalThis.performance = {
        timeOrigin: origin,
        now: () => Date.now() - origin
    };
}
