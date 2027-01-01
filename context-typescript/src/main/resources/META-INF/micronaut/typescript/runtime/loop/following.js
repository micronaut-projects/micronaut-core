// What stands for a bean that a proxy stands in front of, as that of a refreshable bean: every use of it goes to the
// object the bean has at that moment, so that it follows the bean when the bean is created again
(current, advised) => new Proxy({}, {
    get(ignored, key) {
        const call = typeof key === "string" ? advised(key) : null;
        if (call !== null && call !== undefined) {
            return call;
        }
        const target = current();
        const value = Reflect.get(target, key, target);
        return typeof value === "function" ? value.bind(target) : value;
    },
    set(ignored, key, value) {
        const target = current();
        return Reflect.set(target, key, value, target);
    },
    has(ignored, key) {
        return Reflect.has(current(), key);
    },
    // what the engine looks at before Java calls a method by its name
    getOwnPropertyDescriptor(ignored, key) {
        const target = current();
        return Reflect.has(target, key) ? { value: this.get(ignored, key), writable: true, enumerable: Object.hasOwn(target, key), configurable: true } : undefined;
    },
    getPrototypeOf() {
        return Reflect.getPrototypeOf(current());
    },
})
