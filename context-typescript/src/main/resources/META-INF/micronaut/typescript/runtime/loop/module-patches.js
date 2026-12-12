// What patches a module that is running, where a development mode has the modules hand over their scope: a module
// registers what evaluates in its scope, and a patch is a script that is evaluated there. The script gives a class
// the methods of a class that was evaluated beside it. A method the run time calls on every loop is kept beside what
// calls it there, and the new one takes that place.
(function () {
    const scopes = new Map();
    const kept = "__micronautEveryLoop$";
    const give = (to, from, skipped) => {
        for (const key of Reflect.ownKeys(from)) {
            if (skipped.includes(key)) {
                continue;
            }
            const descriptor = Object.getOwnPropertyDescriptor(from, key);
            if (typeof key === "string" && Object.hasOwn(to, kept + key)) {
                Object.defineProperty(to, kept + key, { value: descriptor.value, configurable: true });
            } else {
                Object.defineProperty(to, key, descriptor);
            }
        }
    };
    // what a module calls with what evaluates in its scope: the script is read from the function, so that
    // evaluating it adds no name to the scope
    const register = (path, scope) => { scopes.set(path, scope); };
    globalThis.__micronautModule = register;
    // what a class extends: null where it extends null, which leaves it the prototype of every function
    globalThis.__micronautPatchBase = (type) => {
        const base = Object.getPrototypeOf(type);
        return base === Function.prototype ? null : base;
    };
    globalThis.__micronautPatchClass = (type, patched) => {
        give(type.prototype, patched.prototype, ["constructor"]);
        give(type, patched, ["prototype", "length", "name"]);
    };
    return (path, script) => {
        const scope = scopes.get(path);
        if (scope === undefined) {
            return false;
        }
        register.script = script;
        try {
            scope();
        } finally {
            register.script = undefined;
        }
        return true;
    };
})()
