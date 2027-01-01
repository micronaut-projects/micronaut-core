// What the build writes a call of into a module whose class marks methods @EveryLoop: a call of such a method from
// JavaScript goes to the Java object of the bean, which calls the method on every loop, as a call from Java does.
// The method itself is kept under another name, which the run time calls on each loop. It takes what gives the Java
// object of an object of a bean, and what calls a static method on every loop, and returns the function the build
// calls with the prototype of a class and the names of its methods.
(javaOf, everyStatic) => (prototype, names, type, staticNames, module, exportName) => {
    const keep = (target, name, replace) => {
        const original = target[name];
        const kept = "__micronautEveryLoop$" + name;
        if (typeof original !== "function" || Object.hasOwn(target, kept)) {
            return;
        }
        Object.defineProperty(target, kept, { value: original, configurable: true });
        Object.defineProperty(target, name, { configurable: true, writable: true, value: replace(original, kept) });
    };
    // The method is read where it is kept each time, and not held: a development mode gives the class another
    // one there when the source is edited
    for (const name of names) {
        // through the Java object of the bean, whose method calls every loop
        keep(prototype, name, (original, kept) => function (...args) {
            const java = javaOf(this);
            return java === null || java === undefined ? prototype[kept].apply(this, args) : java[name](...args);
        });
    }
    for (const name of staticNames || []) {
        // through what calls the static methods of the class, which calls every loop
        keep(type, name, (original, kept) => function (...args) {
            const handled = everyStatic(module, exportName, kept, type[kept].constructor.name === "AsyncFunction", args);
            return handled === false ? type[kept].apply(this, args) : handled;
        });
    }
}
