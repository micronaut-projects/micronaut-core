// What the copy of an object holds, of which every event loop has one, and what was assigned to it since. Called with
// the copy, it keeps what each property holds now, down to the values of lists, maps and objects, and answers a
// function. That answers the names of the properties that hold something else when it is called, or nothing where
// none does. Called with a second function, which says of an object whether it is one of Java: such an object is
// compared as a whole.
(copy, isJava) => {
    // answers a function that says whether a value is, or holds, what this one holds now
    const kept = value => {
        if (typeof value !== "object" || value === null || isJava(value)) {
            return now => Object.is(now, value);
        }
        if (Array.isArray(value)) {
            const items = value.map(kept);
            return now => Array.isArray(now) && now.length === items.length && items.every((same, index) => same(now[index]));
        }
        if (value instanceof Map) {
            const entries = Array.from(value, ([key, item]) => [key, kept(item)]);
            return now => now instanceof Map && now.size === entries.length && entries.every(([key, same]) => now.has(key) && same(now.get(key)));
        }
        if (value instanceof Set) {
            // the values of a set are found by what they are, so an object in it is compared as a whole
            const items = new Set(value);
            return now => now instanceof Set && now.size === items.size && Array.from(items).every(item => now.has(item));
        }
        if (value instanceof Date) {
            const time = value.getTime();
            return now => now instanceof Date && Object.is(now.getTime(), time);
        }
        if (ArrayBuffer.isView(value) && !(value instanceof DataView)) {
            const items = value.slice();
            return now => ArrayBuffer.isView(now) && now.length === items.length && items.every((item, index) => Object.is(now[index], item));
        }
        const prototype = Object.getPrototypeOf(value);
        const members = Object.keys(value).map(name => [name, kept(value[name])]);
        return now => typeof now === "object" && now !== null && !isJava(now) && Object.getPrototypeOf(now) === prototype
            && Object.keys(now).length === members.length && members.every(([name, same]) => Object.hasOwn(now, name) && same(now[name]));
    };
    const properties = new Map(Object.keys(copy).map(name => [name, kept(copy[name])]));
    return () => {
        const names = new Set([...properties.keys(), ...Object.keys(copy)]);
        const assigned = Array.from(names).filter(name => !Object.hasOwn(copy, name) || !(properties.get(name)?.(copy[name])));
        return assigned.length === 0 ? undefined : assigned;
    };
}
