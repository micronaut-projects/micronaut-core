// What reaches the method an object has from its class, where the object was given another under the same name.
({
    has(instance, name) {
        return typeof Object.getPrototypeOf(instance)[name] === "function";
    },
    call(instance, name, ...args) {
        return Object.getPrototypeOf(instance)[name].apply(instance, args);
    },
})
