// What the functions that make the Java copies of data share, which the build writes one of for each data class.
// Called with the JsDataCopy of a class, whose methods make the Java lists, and the Java types of the data classes
// its objects hold, it answers the parts the function of that class is put together from:
//
// - FALLBACK, what a part answers for a value it does not copy, which Java then converts
// - heldBy, the class of what is held, by its place among the Java types, and isExtended, whether another class with a
//   Java type extends it
// - one, the copy of an object that is held, and many, the copy of an array of them
// - strings, the copy of an array of strings
(() => {
    const FALLBACK = {};
    // The lists are made and filled by methods of the run time, and not by ArrayList.add: that takes an Object, about
    // which the engine asks a mapping for every value of JavaScript, and it has two forms, between which the engine
    // chooses by asking again.
    return (lists, nested) => {
        const copies = [];
        const held = [];
        // read when first needed: a class whose property is of the class itself is still being initialised
        const copyOf = i => copies[i] ?? (copies[i] = nested[i].static.micronautDataCopy.function());
        const heldBy = i => held[i] ?? (held[i] = nested[i].static.micronautDataCopy.type());
        // a function that does not say was written before functions did, so the objects are asked
        const isExtended = i => copyOf(i).extended !== false;
        const one = (i, value, convert) => value == null ? null : (copyOf(i)(value) ?? convert.convert(value));
        const many = (i, values, convert, each) => {
            if (values === null || values === undefined) {
                return null;
            }
            if (!Array.isArray(values)) {
                return convert.convert(values);
            }
            const copy = copyOf(i);
            // where the class of the elements has it, the function that copies a whole array
            if (copy.many !== undefined) {
                return copy.many(values, each);
            }
            const list = lists.copies(values.length);
            for (let k = 0; k < values.length; k++) {
                const value = values[k];
                list.put(value == null ? null : (copy(value) ?? each.convert(value)));
            }
            return list;
        };
        const strings = values => {
            if (values === null || values === undefined) {
                return null;
            }
            if (!Array.isArray(values)) {
                return FALLBACK;
            }
            const count = values.length;
            for (let k = 0; k < count; k++) {
                const value = values[k];
                if (value != null && typeof value !== "string") {
                    return FALLBACK;
                }
            }
            switch (count) {
                case 1: return lists.strings1(values[0] ?? null);
                case 2: return lists.strings2(values[0] ?? null, values[1] ?? null);
                case 3: return lists.strings3(values[0] ?? null, values[1] ?? null, values[2] ?? null);
                case 4: return lists.strings4(values[0] ?? null, values[1] ?? null, values[2] ?? null, values[3] ?? null);
            }
            const list = lists.strings(count);
            for (let k = 0; k < count; k++) {
                list.put(values[k] ?? null);
            }
            return list;
        };
        return { FALLBACK, heldBy, isExtended, one, many, strings };
    };
})()
