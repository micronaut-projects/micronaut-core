// What ties an object of a class that extends a Java class to its Java object, and finds the prototype such a class
// has in place of the Java class: the prototype that stands for the Java class is the last one before that of Object.
(function () {
    const JAVA = Symbol.for("micronaut.java");
    return function (instance, java, methods, prefix, converted) {
        if (instance[JAVA] === undefined) {
            Object.defineProperty(instance, JAVA, { value: java });
        }
        // name/4 says that an overload of four parameters takes varargs, name#3 that one of three does
        // not: a call that matches no fixed overload gives what is beyond the last but one parameter of a
        // varargs overload as the array the Java method of the bridge takes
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
        const pack = (name, args) => {
            const counts = varargs.get(name);
            if (counts === undefined || (fixed.get(name) ?? []).includes(args.length)) {
                return args;
            }
            for (const count of counts) {
                const last = args[count - 1];
                const given = args.length === count && (Array.isArray(last) || (last != null && typeof last === "object" && "length" in last && !(typeof last === "string")));
                if (args.length >= count - 1 && !given) {
                    return [...args.slice(0, count - 1), args.slice(count - 1)];
                }
            }
            return args;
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
                        return converted(this[JAVA][prefix + name](...pack(name, args)));
                    },
                    writable: true,
                    configurable: true,
                });
            }
        }
    };
})()
