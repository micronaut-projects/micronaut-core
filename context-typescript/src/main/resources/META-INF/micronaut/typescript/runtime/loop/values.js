// What the Java of an event loop has JavaScript make, as only JavaScript can: a promise that Java settles, what for
// await iterates, an object of a prototype, the answer of instanceof, and the empty objects and collections that
// Java fills; and what only JavaScript can say of a promise. The loop keeps each function, and calls it on its thread.
({
    // a promise, given the functions that settle it: the register is called with them at once
    promise: (register) => new Promise((resolve, reject) => {
        register(resolve, reject);
    }),
    // says of a promise that Java follows it later, so that a rejection until then is none that nothing handles. Any
    // other thenable is left alone: it may begin what it stands for as its then is called.
    followedLater: (value) => {
        if (value instanceof Promise) {
            Promise.prototype.then.call(value, undefined, () => undefined);
        }
    },
    // the iterator of what for await can iterate, or null for anything else
    asyncIterator: (value) => value != null && typeof value[Symbol.asyncIterator] === 'function' ? value[Symbol.asyncIterator]() : null,
    asyncIterable: (value) => value != null && typeof value[Symbol.asyncIterator] === 'function',
    objectOf: (prototype) => Object.create(prototype),
    prototypeOf: (object) => Object.getPrototypeOf(object),
    instanceOf: (value, type) => value instanceof type,
    define: (object, key, value) => {
        Object.defineProperty(object, key, { value, writable: true, enumerable: true, configurable: true });
    },
    undefined: () => undefined,
    array: () => [],
    object: () => ({}),
    map: () => new Map(),
    set: () => new Set(),
    bigInt: (text) => BigInt(text)
})
