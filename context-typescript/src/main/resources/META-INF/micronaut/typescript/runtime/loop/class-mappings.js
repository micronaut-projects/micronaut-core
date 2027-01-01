// What is known of the class of an object, by the prototype of the object. Called with an object, it answers the
// mapping of its class, false for an object of no class that has one, and nothing where no object of that prototype
// was asked about yet. Called with an answer as well, it keeps the answer. A WeakMap keeps a prototype no longer than
// the loop has objects of it.
(() => {
    const known = new WeakMap();
    return (value, answer) => {
        const prototype = Object.getPrototypeOf(value);
        if (prototype === null) {
            return false;
        }
        if (answer === undefined) {
            return known.get(prototype);
        }
        known.set(prototype, answer);
    };
})()
