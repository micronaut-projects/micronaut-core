// What ties an object of a class that extends a Java class to its Java object, and finds the prototype such a class
// has in place of the Java class: the prototype that stands for the Java class is the last one before that of Object.
(function () {
    const JAVA = Symbol.for("micronaut.java");
    return function (instance, java, methods, prefix, varargsPrefix, converted) {
        if (instance[JAVA] === undefined) {
            Object.defineProperty(instance, JAVA, { value: java });
        }
        // name/4 says that an overload of four parameters takes varargs, name#3 that one of three does
        // not: a call that matches no fixed overload gives what is beyond the last but one parameter of a
        // varargs overload as the array that the bridge to it takes
        const fixed = new Map();
        const varargs = new Map();
        for (const entry of methods) {
            const at = Math.max(entry.lastIndexOf("/"), entry.lastIndexOf("#"));
            if (at > 0) {
                const target = entry[at] === "/" ? varargs : fixed;
                const name = entry.substring(0, at);
                target.set(name, [...(target.get(name) ?? []), Number(entry.substring(at + 1))]);
            }
        }
        const call = (java, name, args) => {
            // where an overload takes as many parameters, the types decide: the build wrote one that takes what the
            // varargs are given one by one, unless Java prefers the other for any of it
            if (!(fixed.get(name) ?? []).includes(args.length)) {
                for (const count of varargs.get(name) ?? []) {
                    if (args.length < count - 1) {
                        continue;
                    }
                    const last = args[count - 1];
                    const given = args.length === count && (Array.isArray(last) || (last != null && typeof last === "object" && "length" in last && !(typeof last === "string")));
                    // the bridge that no other overload has the name of, where there is another overload
                    const bridge = varargsPrefix + name in java ? varargsPrefix + name : prefix + name;
                    return java[bridge](...(given ? args : [...args.slice(0, count - 1), args.slice(count - 1)]));
                }
            }
            return java[prefix + name](...args);
        };
        let base = Object.getPrototypeOf(instance);
        for (let next = Object.getPrototypeOf(base); next !== null && next !== Object.prototype; next = Object.getPrototypeOf(next)) {
            base = next;
        }
        for (const name of methods) {
            if (name.includes("/") || name.includes("#")) {
                continue;
            }
            if (!Object.prototype.hasOwnProperty.call(base, name)) {
                Object.defineProperty(base, name, {
                    value: function (...args) {
                        return converted(call(this[JAVA], name, args));
                    },
                    writable: true,
                    configurable: true,
                });
            }
        }
    };
})()
