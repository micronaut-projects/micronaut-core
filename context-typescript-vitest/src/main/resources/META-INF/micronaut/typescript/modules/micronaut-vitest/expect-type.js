// expect-type is published in the CommonJS format, which the run time does not load. What it does at run time is
// nothing: its assertions are for the compiler, and every one of them returns the same object.
const nothing = () => true;
const assertion = new Proxy(nothing, {
    get: (target, name) => (name === "then" ? undefined : assertion),
    apply: () => true
});

export const expectTypeOf = () => assertion;
