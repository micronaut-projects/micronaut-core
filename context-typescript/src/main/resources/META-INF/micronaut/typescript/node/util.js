// The module node:util, written for this run time: a subset of what Node.js has, with inspect and format writing a
// value as Node.js writes it in the common cases. The console of the run time writes what it logs with them. What
// Node.js has and this module has not throws an error that says so.
const unsupported = (name) => {
    throw new Error("node:util has no " + name + " in Micronaut: the module is a subset written for the run time, and there is no Node.js");
};

const customInspect = Symbol.for("nodejs.util.inspect.custom");
const customPromisify = Symbol.for("nodejs.util.promisify.custom");

const tagOf = (value) => Object.prototype.toString.call(value).slice(8, -1);
const isJava = (value) => typeof Java !== "undefined" && typeof Java.isJavaObject === "function" && Java.isJavaObject(value);
const TypedArray = Object.getPrototypeOf(Uint8Array);
const typedArrayName = (value) => ArrayBuffer.isView(value) && !(value instanceof DataView) ? Object.getOwnPropertyDescriptor(TypedArray.prototype, Symbol.toStringTag).get.call(value) : undefined;
const has = (check) => (value) => {
    try {
        check(value);
        return true;
    } catch {
        return false;
    }
};
const isMap = has((value) => Map.prototype.has.call(value));
const isSet = has((value) => Set.prototype.has.call(value));
const isWeakMap = has((value) => WeakMap.prototype.has.call(value, {}));
const isWeakSet = has((value) => WeakSet.prototype.has.call(value, {}));
const isDate = has((value) => Date.prototype.getTime.call(value));
const regExpSource = Object.getOwnPropertyDescriptor(RegExp.prototype, "source").get;
const isRegExp = (value) => value !== RegExp.prototype && has((pattern) => regExpSource.call(pattern))(value);
const isArrayBuffer = has((value) => Object.getOwnPropertyDescriptor(ArrayBuffer.prototype, "byteLength").get.call(value));
const isSharedArrayBuffer = (value) => typeof SharedArrayBuffer !== "undefined"
    && has((shared) => Object.getOwnPropertyDescriptor(SharedArrayBuffer.prototype, "byteLength").get.call(shared))(value);
const isPromise = (value) => value instanceof Promise || tagOf(value) === "Promise" && typeof value?.then === "function";
const isNativeError = (value) => value instanceof Error || tagOf(value) === "Error";
const isBoxed = (value, type, valueOf) => typeof value === "object" && value !== null && has((boxed) => valueOf.call(boxed))(value) && typeof valueOf.call(value) === type;
const isNumberObject = (value) => isBoxed(value, "number", Number.prototype.valueOf);
const isStringObject = (value) => isBoxed(value, "string", String.prototype.valueOf);
const isBooleanObject = (value) => isBoxed(value, "boolean", Boolean.prototype.valueOf);
const isBigIntObject = (value) => isBoxed(value, "bigint", BigInt.prototype.valueOf);
const isSymbolObject = (value) => isBoxed(value, "symbol", Symbol.prototype.valueOf);
const AsyncFunction = (async () => undefined).constructor;
const GeneratorFunction = (function* () {}).constructor;
const AsyncGeneratorFunction = (async function* () {}).constructor;

export const types = {
    isAnyArrayBuffer: (value) => isArrayBuffer(value) || isSharedArrayBuffer(value),
    isArrayBuffer,
    isArrayBufferView: (value) => ArrayBuffer.isView(value),
    isAsyncFunction: (value) => value instanceof AsyncFunction || value instanceof AsyncGeneratorFunction,
    isBigInt64Array: (value) => typedArrayName(value) === "BigInt64Array",
    isBigIntObject,
    isBigUint64Array: (value) => typedArrayName(value) === "BigUint64Array",
    isBooleanObject,
    isBoxedPrimitive: (value) => isNumberObject(value) || isStringObject(value) || isBooleanObject(value) || isBigIntObject(value) || isSymbolObject(value),
    isDataView: (value) => ArrayBuffer.isView(value) && typedArrayName(value) === undefined,
    isDate,
    isFloat32Array: (value) => typedArrayName(value) === "Float32Array",
    isFloat64Array: (value) => typedArrayName(value) === "Float64Array",
    isGeneratorFunction: (value) => value instanceof GeneratorFunction || value instanceof AsyncGeneratorFunction,
    isGeneratorObject: (value) => ["Generator", "AsyncGenerator"].includes(tagOf(value)),
    isInt8Array: (value) => typedArrayName(value) === "Int8Array",
    isInt16Array: (value) => typedArrayName(value) === "Int16Array",
    isInt32Array: (value) => typedArrayName(value) === "Int32Array",
    isMap,
    isMapIterator: (value) => tagOf(value) === "Map Iterator",
    isNativeError,
    isNumberObject,
    isPromise,
    isRegExp,
    isSet,
    isSetIterator: (value) => tagOf(value) === "Set Iterator",
    isSharedArrayBuffer,
    isStringObject,
    isSymbolObject,
    isTypedArray: (value) => typedArrayName(value) !== undefined,
    isUint8Array: (value) => typedArrayName(value) === "Uint8Array",
    isUint8ClampedArray: (value) => typedArrayName(value) === "Uint8ClampedArray",
    isUint16Array: (value) => typedArrayName(value) === "Uint16Array",
    isUint32Array: (value) => typedArrayName(value) === "Uint32Array",
    isWeakMap,
    isWeakSet,
    // what only the engine can tell
    isProxy: () => unsupported("types.isProxy"),
    isExternal: () => unsupported("types.isExternal"),
    isModuleNamespaceObject: () => unsupported("types.isModuleNamespaceObject"),
    isArgumentsObject: (value) => tagOf(value) === "Arguments",
    isCryptoKey: (value) => typeof CryptoKey !== "undefined" && value instanceof CryptoKey,
    isKeyObject: () => false
};

const defaultOptions = {
    showHidden: false,
    depth: 2,
    colors: false,
    customInspect: true,
    maxArrayLength: 100,
    maxStringLength: 10000,
    breakLength: 80,
    compact: 3,
    sorted: false,
    getters: false
};

const quote = (text) => {
    const mark = !text.includes("'") ? "'" : !text.includes("\"") ? "\"" : !text.includes("`") && !text.includes("${") ? "`" : "'";
    let out = "";
    for (const character of text) {
        const code = character.codePointAt(0);
        out += character === mark || character === "\\" ? "\\" + character
            : character === "\n" ? "\\n" : character === "\t" ? "\\t" : character === "\r" ? "\\r" : character === "\b" ? "\\b" : character === "\f" ? "\\f"
            : character === "\v" ? "\\v" : code < 0x20 || code === 0x7f ? "\\x" + code.toString(16).toUpperCase().padStart(2, "0") : character;
    }
    return mark + out + mark;
};

const IDENTIFIER = /^[A-Za-z_$][\w$]*$/;
const key = (name) => typeof name === "symbol" ? "[" + name.toString() + "]" : IDENTIFIER.test(name) ? name : quote(name);

const primitive = (value, context, top) => {
    switch (typeof value) {
        case "string": {
            if (top && !context.quoteTop) {
                return value;
            }
            const most = context.maxStringLength ?? Infinity;
            return value.length > most ? quote(value.slice(0, most)) + "... " + (value.length - most) + " more character" + (value.length - most > 1 ? "s" : "") : quote(value);
        }
        case "number":
            return Object.is(value, -0) ? "-0" : String(value);
        case "bigint":
            return value + "n";
        case "symbol":
            return value.toString();
        case "undefined":
            return "undefined";
        default:
            return String(value);
    }
};

const constructorName = (value) => {
    for (let object = value; object !== null && object !== undefined; object = Object.getPrototypeOf(object)) {
        const descriptor = Object.getOwnPropertyDescriptor(object, "constructor");
        if (descriptor !== undefined && typeof descriptor.value === "function" && descriptor.value.name !== "") {
            return descriptor.value.name;
        }
    }
    return null;
};

const prefix = (name, tag, fallback, size = "") => {
    if (name === null) {
        return "[" + fallback + size + ": null prototype] ";
    }
    return name + size + (tag !== "" && tag !== name ? " [" + tag + "]" : "") + " ";
};

const functionBase = (value, name, tag) => {
    const source = Function.prototype.toString.call(value);
    let base;
    if (source.startsWith("class") && /^class\b/.test(source)) {
        base = "[class " + (value.name || "(anonymous)");
        const parent = Object.getPrototypeOf(value);
        if (parent !== Function.prototype && parent !== null && parent.name) {
            base += " extends " + parent.name;
        }
        base += "]";
    } else {
        const kind = value instanceof AsyncGeneratorFunction ? "AsyncGeneratorFunction" : value instanceof AsyncFunction ? "AsyncFunction"
            : value instanceof GeneratorFunction ? "GeneratorFunction" : "Function";
        base = "[" + kind + (value.name ? ": " + value.name : " (anonymous)") + "]";
    }
    if (name === null) {
        base += " [null prototype]";
    }
    if (tag !== "" && tag !== name) {
        base += " [" + tag + "]";
    }
    return base;
};

const errorBase = (value, keys) => {
    const stack = typeof value.stack === "string" && value.stack.length > 0 ? value.stack : null;
    const name = value.name ?? "Error";
    const message = value.message ?? "";
    let base = stack ?? (message === "" ? String(name) : name + ": " + message);
    if (stack === null) {
        base = "[" + base + "]";
    }
    for (const hidden of ["stack", "message"]) {
        const at = keys.indexOf(hidden);
        if (at >= 0) {
            keys.splice(at, 1);
        }
    }
    return base;
};

const property = (value, name, context, depth, kind) => {
    const descriptor = Object.getOwnPropertyDescriptor(value, name) ?? { value: value[name], enumerable: true };
    let text;
    if (descriptor.get !== undefined || descriptor.set !== undefined) {
        const label = descriptor.get !== undefined ? (descriptor.set !== undefined ? "Getter/Setter" : "Getter") : "Setter";
        if (context.getters && descriptor.get !== undefined) {
            try {
                text = "[" + label + ": " + formatValue(descriptor.get.call(value), context, depth + 1) + "]";
            } catch (e) {
                text = "[" + label + ": <Inspection threw (" + (e?.message ?? e) + ")>]";
            }
        } else {
            text = "[" + label + "]";
        }
    } else {
        text = formatValue(descriptor.value, context, depth + 1);
    }
    if (kind === "array") {
        return text;
    }
    const shown = descriptor.enumerable === false ? "[" + (typeof name === "symbol" ? name.toString() : name) + "]" : key(name);
    return shown + ": " + text;
};

const combine = (context, output, base, braces, depth) => {
    if (context.compact !== false && context.compact >= 1 && context.currentDepth - depth < context.compact) {
        const start = output.length + context.indentation + braces[0].length + base.length + 10;
        const total = output.reduce((sum, entry) => sum + entry.length, 0) + output.length + start;
        if (total <= context.breakLength && !base.includes("\n") && !output.some((entry) => entry.includes("\n"))) {
            return (base ? base + " " : "") + braces[0] + " " + output.join(", ") + " " + braces[1];
        }
    }
    const indentation = "\n" + " ".repeat(context.indentation);
    return (base ? base + " " : "") + braces[0] + indentation + "  " + output.join("," + indentation + "  ") + indentation + braces[1];
};

const entriesOf = (list, context, depth, most) => {
    const output = [];
    let index = 0;
    for (const entry of list) {
        if (index >= most) {
            break;
        }
        output.push(entry(context, depth));
        index++;
    }
    return output;
};

const more = (output, left, what) => {
    if (left > 0) {
        output.push("... " + left + " more " + what + (left > 1 ? "s" : ""));
    }
};

function formatValue(value, context, depth, top = false) {
    if (value === null) {
        return "null";
    }
    if (typeof value !== "object" && typeof value !== "function") {
        return primitive(value, context, top);
    }
    if (isJava(value)) {
        // an object of Java is what its toString gives
        try {
            return String(value);
        } catch {
            return "[Java object]";
        }
    }
    if (context.customInspect) {
        let custom;
        try {
            custom = value[customInspect];
        } catch {
            custom = undefined;
        }
        if (typeof custom === "function" && custom !== inspect) {
            const left = context.depth === null ? null : context.depth - depth;
            const result = custom.call(value, left, { ...context.options, depth: left }, inspect);
            if (result !== value) {
                return typeof result === "string" ? result.replaceAll("\n", "\n" + " ".repeat(context.indentation)) : formatValue(result, context, depth);
            }
        }
    }
    if (context.seen.includes(value)) {
        if (!context.circular.has(value)) {
            context.circular.set(value, context.circular.size + 1);
        }
        return "[Circular *" + context.circular.get(value) + "]";
    }
    return formatRaw(value, context, depth);
}

function formatRaw(value, context, depth) {
    const name = constructorName(value);
    let tag = "";
    try {
        const given = value[Symbol.toStringTag];
        tag = typeof given === "string" ? given : "";
    } catch {
        tag = "";
    }
    let keys;
    try {
        keys = context.showHidden ? Object.getOwnPropertyNames(value) : Object.keys(value);
        keys = keys.concat(Object.getOwnPropertySymbols(value).filter((symbol) => context.showHidden || Object.prototype.propertyIsEnumerable.call(value, symbol)));
    } catch {
        return String(value);
    }
    let base = "";
    let braces = ["{", "}"];
    let kind = "object";
    let entries = [];
    let noEntries = "";
    const size = (count) => "(" + count + ")";
    const array = typedArrayName(value);
    if (Array.isArray(value)) {
        kind = "array";
        keys = keys.filter((name) => typeof name === "symbol" || !/^(0|[1-9]\d*)$/.test(name) || Number(name) >= value.length);
        if (context.showHidden) {
            keys = keys.filter((name) => name !== "length");
        }
        braces = [name !== "Array" || tag !== "" ? prefix(name, tag, "Array", size(value.length)) + "[" : "[", "]"];
        noEntries = braces[0] + "]";
        entries = function* () {
            let holes = 0;
            const flush = function* () {
                if (holes > 0) {
                    const count = holes;
                    holes = 0;
                    yield () => "<" + count + " empty item" + (count > 1 ? "s" : "") + ">";
                }
            };
            for (let i = 0; i < value.length; i++) {
                if (!Object.hasOwn(value, i)) {
                    holes++;
                    continue;
                }
                yield* flush();
                yield (inner, level) => property(value, i, inner, level, "array");
            }
            yield* flush();
        };
    } else if (array !== undefined) {
        kind = "array";
        keys = keys.filter((name) => typeof name === "symbol" || !/^(0|[1-9]\d*)$/.test(name));
        braces = [prefix(name, tag, array, size(value.length)) + "[", "]"];
        noEntries = braces[0] + "]";
        entries = function* () {
            for (let i = 0; i < value.length; i++) {
                yield (inner) => primitive(value[i], inner, false);
            }
        };
    } else if (isSet(value)) {
        braces = [prefix(name, tag, "Set", size(value.size)) + "{", "}"];
        noEntries = braces[0] + "}";
        entries = function* () {
            for (const member of Set.prototype.values.call(value)) {
                yield (inner, level) => formatValue(member, inner, level + 1);
            }
        };
    } else if (isMap(value)) {
        braces = [prefix(name, tag, "Map", size(value.size)) + "{", "}"];
        noEntries = braces[0] + "}";
        entries = function* () {
            for (const [mapKey, mapped] of Map.prototype.entries.call(value)) {
                yield (inner, level) => formatValue(mapKey, inner, level + 1) + " => " + formatValue(mapped, inner, level + 1);
            }
        };
    } else if (typeof value === "function") {
        base = functionBase(value, name, tag);
        if (keys.length === 0) {
            return base;
        }
    } else if (isRegExp(value)) {
        base = RegExp.prototype.toString.call(value);
        if (name !== "RegExp") {
            base = prefix(name, tag, "RegExp") + base;
        }
        if (keys.length === 0) {
            return base;
        }
    } else if (isDate(value)) {
        const time = Date.prototype.getTime.call(value);
        base = Number.isNaN(time) ? "Invalid Date" : Date.prototype.toISOString.call(value);
        if (name !== "Date") {
            base = prefix(name, tag, "Date") + base;
        }
        if (keys.length === 0) {
            return base;
        }
    } else if (isNativeError(value)) {
        base = errorBase(value, keys);
        if (Object.hasOwn(value, "cause") && !keys.includes("cause")) {
            keys.push("cause");
        }
        if (keys.length === 0) {
            return base;
        }
    } else if (types.isAnyArrayBuffer(value)) {
        const bytes = new Uint8Array(value);
        const shown = Array.from(bytes.subarray(0, 50), (byte) => byte.toString(16).padStart(2, "0")).join(" ");
        braces = [prefix(name, tag, isArrayBuffer(value) ? "ArrayBuffer" : "SharedArrayBuffer") + "{", "}"];
        entries = function* () {
            yield () => "[Uint8Contents]: <" + shown + (bytes.length > 50 ? " ... " + (bytes.length - 50) + " more byte" + (bytes.length - 50 > 1 ? "s" : "") : "") + ">";
            yield () => "byteLength: " + bytes.length;
        };
    } else if (types.isBoxedPrimitive(value)) {
        const boxed = value.valueOf();
        const type = typeof boxed;
        base = "[" + type[0].toUpperCase() + type.slice(1) + (name !== null && name !== type[0].toUpperCase() + type.slice(1) ? " (" + name + ")" : "") + ": "
            + primitive(boxed, { ...context, quoteTop: true }, true) + "]";
        if (type === "string") {
            keys = keys.filter((name) => typeof name === "symbol" || !/^(0|[1-9]\d*)$/.test(name));
        }
        if (keys.length === 0) {
            return base;
        }
    } else if (isPromise(value)) {
        // what a promise has settled with is known to the engine alone
        braces = [prefix(name, tag, "Promise") + "{", "}"];
        noEntries = braces[0] + "}";
    } else if (isWeakMap(value) || isWeakSet(value)) {
        braces = [prefix(name, tag, isWeakMap(value) ? "WeakMap" : "WeakSet") + "{", "}"];
        entries = function* () {
            yield () => "<items unknown>";
        };
    } else {
        if (name !== "Object" || tag !== "") {
            braces = [prefix(name, tag, "Object") + "{", "}"];
        }
        noEntries = braces[0] + "}";
    }
    if (context.depth !== null && depth > context.depth) {
        const short = name === null ? "[Object: null prototype]" : name + (tag !== "" && tag !== name ? " [" + tag + "]" : "");
        return "[" + (Array.isArray(value) ? "Array" : short) + "]";
    }
    context.seen.push(value);
    context.currentDepth = depth;
    let output;
    try {
        const most = kind === "array" || isSet(value) || isMap(value) ? (context.maxArrayLength ?? Infinity) : Infinity;
        const list = typeof entries === "function" ? entries() : entries;
        context.indentation += 2;
        output = entriesOf(list, context, depth, most);
        if (most !== Infinity) {
            const length = kind === "array" ? value.length : value.size;
            const shown = kind === "array" && Array.isArray(value) ? countShown(value, most) : Math.min(length, most);
            more(output, length - shown, "item");
        }
        if (context.sorted) {
            keys.sort((a, b) => String(a) < String(b) ? -1 : 1);
        }
        for (const name of keys) {
            output.push(property(value, name, context, depth, "object"));
        }
        context.indentation -= 2;
    } finally {
        context.seen.pop();
    }
    const reference = context.circular.get(value);
    if (reference !== undefined) {
        const mark = "<ref *" + reference + ">";
        base = base === "" ? mark : mark + " " + base;
    }
    if (output.length === 0) {
        if (base !== "" && reference === undefined) {
            return base;
        }
        return (base ? base + " " : "") + (noEntries || braces[0] + braces[1]);
    }
    return combine(context, output, base, braces, depth);
}

// how many elements of an array the entries shown stand for, a run of holes being one entry
const countShown = (value, most) => {
    let entries = 0;
    let i = 0;
    while (i < value.length && entries < most) {
        if (Object.hasOwn(value, i)) {
            i++;
        } else {
            while (i < value.length && !Object.hasOwn(value, i)) {
                i++;
            }
        }
        entries++;
    }
    return i;
};

export function inspect(value, options = undefined, ...legacy) {
    let given = options;
    if (typeof options === "boolean" || legacy.length > 0) {
        // the arguments of old: showHidden, depth, colors
        given = { showHidden: Boolean(options) };
        if (legacy[0] !== undefined) {
            given.depth = legacy[0];
        }
    }
    const merged = { ...inspect.defaultOptions, ...(given ?? {}) };
    const context = {
        ...merged,
        depth: merged.depth === null || merged.depth === Infinity ? null : merged.depth,
        options: merged,
        seen: [],
        circular: new Map(),
        indentation: 0,
        currentDepth: 0,
        quoteTop: true
    };
    return formatValue(value, context, 0, true);
}

inspect.custom = customInspect;
inspect.defaultOptions = defaultOptions;
// there are no colours: what is logged goes to a logger
inspect.colors = Object.create(null);
inspect.styles = Object.create(null);

export function formatWithOptions(options, ...args) {
    const first = args[0];
    const parts = [];
    let next = 0;
    if (typeof first === "string") {
        next = 1;
        if (args.length === 1) {
            return first;
        }
        let out = "";
        let last = 0;
        for (let i = 0; i < first.length - 1; i++) {
            if (first[i] !== "%") {
                continue;
            }
            const directive = first[i + 1];
            let replaced;
            if (directive === "%") {
                replaced = "%";
            } else if (next >= args.length) {
                continue;
            } else {
                const arg = args[next];
                switch (directive) {
                    case "s":
                        replaced = typeof arg === "bigint" ? arg + "n" : typeof arg === "number" && Object.is(arg, -0) ? "-0"
                            : typeof arg === "object" && arg !== null && !isJava(arg) && !hasOwnToString(arg) ? inspect(arg, { ...options, depth: 0, colors: false, compact: 3 })
                            : typeof arg === "function" && !hasOwnToString(arg) ? inspect(arg, { ...options, depth: 0 }) : String(arg);
                        break;
                    case "d":
                        replaced = typeof arg === "bigint" ? arg + "n" : typeof arg === "symbol" ? "NaN" : primitive(Number(arg), {}, false);
                        break;
                    case "i":
                        replaced = typeof arg === "bigint" ? arg + "n" : typeof arg === "symbol" ? "NaN" : primitive(Number.parseInt(arg), {}, false);
                        break;
                    case "f":
                        replaced = typeof arg === "symbol" ? "NaN" : primitive(Number.parseFloat(arg), {}, false);
                        break;
                    case "j":
                        try {
                            replaced = JSON.stringify(arg);
                        } catch (e) {
                            if (!(e instanceof TypeError)) {
                                throw e;
                            }
                            replaced = "[Circular]";
                        }
                        break;
                    case "o":
                        replaced = inspect(arg, { ...options, showHidden: true, depth: 4 });
                        break;
                    case "O":
                        replaced = inspect(arg, options);
                        break;
                    case "c":
                        replaced = "";
                        break;
                    default:
                        continue;
                }
                next++;
            }
            out += first.slice(last, i) + replaced;
            last = i + 2;
            i++;
        }
        parts.push(out + first.slice(last));
    }
    for (; next < args.length; next++) {
        const arg = args[next];
        parts.push(typeof arg === "string" ? arg : inspect(arg, options));
    }
    return parts.join(" ");
}

// whether String() of an object gives more than its tag: an error, or an object with a toString of its own
const hasOwnToString = (value) => {
    if (isNativeError(value)) {
        return true;
    }
    for (let object = value; object !== null && object !== Object.prototype && object !== Function.prototype; object = Object.getPrototypeOf(object)) {
        if (Object.hasOwn(object, "toString") && typeof object.toString === "function") {
            return !isDate(value) || object !== Date.prototype;
        }
    }
    return false;
};

export const format = (...args) => formatWithOptions(undefined, ...args);

export function promisify(original) {
    if (typeof original !== "function") {
        throw new TypeError("The \"original\" argument must be of type function. Received " + (original === null ? "null" : typeof original));
    }
    const custom = original[customPromisify];
    if (custom !== undefined) {
        if (typeof custom !== "function") {
            throw new TypeError("The \"util.promisify.custom\" property must be of type function");
        }
        return Object.defineProperty(custom, customPromisify, { value: custom, enumerable: false, writable: false, configurable: true });
    }
    const promisified = function (...args) {
        return new Promise((resolve, reject) => {
            original.call(this, ...args, (error, ...values) => {
                if (error) {
                    reject(error);
                } else {
                    resolve(values[0]);
                }
            });
        });
    };
    Object.setPrototypeOf(promisified, Object.getPrototypeOf(original));
    Object.defineProperty(promisified, customPromisify, { value: promisified, enumerable: false, writable: false, configurable: true });
    return Object.defineProperties(promisified, Object.getOwnPropertyDescriptors(original));
}

promisify.custom = customPromisify;

export function callbackify(original) {
    if (typeof original !== "function") {
        throw new TypeError("The \"original\" argument must be of type function. Received " + (original === null ? "null" : typeof original));
    }
    const callbackified = function (...args) {
        const callback = args.pop();
        if (typeof callback !== "function") {
            throw new TypeError("The last argument must be of type function");
        }
        original.apply(this, args).then((value) => queueMicrotask(() => callback(null, value)), (reason) => queueMicrotask(() => {
            // a callback tells of a failure by a first argument that is not falsy
            callback(reason || Object.assign(new Error("Promise was rejected with a falsy value"), { reason, code: "ERR_FALSY_VALUE_REJECTION" }));
        }));
    };
    Object.setPrototypeOf(callbackified, Object.getPrototypeOf(original));
    return Object.defineProperties(callbackified, Object.getOwnPropertyDescriptors(original));
}

export function inherits(constructor, parent) {
    if (typeof constructor !== "function") {
        throw new TypeError("The \"ctor\" argument must be of type function");
    }
    if (typeof parent !== "function" || parent.prototype === undefined || parent.prototype === null) {
        throw new TypeError("The \"superCtor\" argument must be a function with a prototype");
    }
    Object.defineProperty(constructor, "super_", { value: parent, writable: true, configurable: true });
    Object.setPrototypeOf(constructor.prototype, parent.prototype);
}

const warned = new Set();
export function deprecate(original, message, code = undefined) {
    let told = false;
    const deprecated = function (...args) {
        if (!told && (code === undefined || !warned.has(code))) {
            told = true;
            if (code !== undefined) {
                warned.add(code);
            }
            console.warn((code === undefined ? "" : "[" + code + "] ") + "DeprecationWarning: " + message);
        }
        return new.target ? Reflect.construct(original, args, new.target) : original.apply(this, args);
    };
    Object.setPrototypeOf(deprecated, original);
    if (original.prototype) {
        deprecated.prototype = original.prototype;
    }
    return deprecated;
}

export function debuglog(section) {
    const wanted = String(globalThis.process?.env?.NODE_DEBUG ?? "").split(",").map((name) => name.trim().toUpperCase()).filter((name) => name.length > 0);
    const name = String(section).toUpperCase();
    const enabled = wanted.some((pattern) => new RegExp("^" + pattern.replace(/[.+?^${}()|[\]\\]/g, "\\$&").replaceAll("*", ".*") + "$").test(name));
    const log = enabled ? (...args) => console.error(name + ": " + format(...args)) : () => undefined;
    log.enabled = enabled;
    return log;
}

export const debug = debuglog;

const same = (a, b, strict) => strict ? Object.is(a, b) : a == b || (a !== a && b !== b);

const ownKeys = (value, strict) => {
    const keys = Object.keys(value);
    return strict ? keys.concat(Object.getOwnPropertySymbols(value).filter((symbol) => Object.prototype.propertyIsEnumerable.call(value, symbol))) : keys;
};

function deepEqual(a, b, strict, memo) {
    if (typeof a !== "object" || typeof b !== "object" || a === null || b === null) {
        if (typeof a === "function" || typeof b === "function") {
            return a === b;
        }
        return same(a, b, strict);
    }
    if (a === b) {
        return true;
    }
    if (strict && Object.getPrototypeOf(a) !== Object.getPrototypeOf(b)) {
        return false;
    }
    const tag = tagOf(a);
    if (tag !== tagOf(b) || Array.isArray(a) !== Array.isArray(b)) {
        return false;
    }
    const seen = memo.get(a);
    if (seen !== undefined && seen.has(b)) {
        return true;
    }
    if (seen === undefined) {
        memo.set(a, new Set([b]));
    } else {
        seen.add(b);
    }
    if (isDate(a)) {
        if (!isDate(b) || Date.prototype.getTime.call(a) !== Date.prototype.getTime.call(b)) {
            return false;
        }
    } else if (isRegExp(a)) {
        if (!isRegExp(b) || a.source !== b.source || a.flags !== b.flags || a.lastIndex !== b.lastIndex) {
            return false;
        }
    } else if (isNativeError(a)) {
        if (a.message !== b.message || a.name !== b.name) {
            return false;
        }
    } else if (types.isBoxedPrimitive(a)) {
        if (!types.isBoxedPrimitive(b) || !Object.is(a.valueOf(), b.valueOf())) {
            return false;
        }
    } else if (ArrayBuffer.isView(a)) {
        if (!ArrayBuffer.isView(b) || a.byteLength !== b.byteLength) {
            return false;
        }
        const left = new Uint8Array(a.buffer, a.byteOffset, a.byteLength);
        const right = new Uint8Array(b.buffer, b.byteOffset, b.byteLength);
        if (strict || !(a instanceof Float32Array || a instanceof Float64Array)) {
            for (let i = 0; i < left.length; i++) {
                if (left[i] !== right[i]) {
                    return false;
                }
            }
        } else {
            for (let i = 0; i < a.length; i++) {
                if (!same(a[i], b[i], false)) {
                    return false;
                }
            }
        }
    } else if (types.isAnyArrayBuffer(a)) {
        if (!types.isAnyArrayBuffer(b) || a.byteLength !== b.byteLength) {
            return false;
        }
        const left = new Uint8Array(a);
        const right = new Uint8Array(b);
        for (let i = 0; i < left.length; i++) {
            if (left[i] !== right[i]) {
                return false;
            }
        }
    } else if (isSet(a)) {
        if (!isSet(b) || a.size !== b.size) {
            return false;
        }
        const unmatched = [...b];
        for (const member of a) {
            const at = unmatched.findIndex((other) => deepEqual(member, other, strict, memo));
            if (at < 0) {
                return false;
            }
            unmatched.splice(at, 1);
        }
    } else if (isMap(a)) {
        if (!isMap(b) || a.size !== b.size) {
            return false;
        }
        const unmatched = [...b];
        for (const [mapKey, mapped] of a) {
            const at = unmatched.findIndex(([otherKey, other]) => deepEqual(mapKey, otherKey, strict, memo) && deepEqual(mapped, other, strict, memo));
            if (at < 0) {
                return false;
            }
            unmatched.splice(at, 1);
        }
    }
    if (Array.isArray(a) && a.length !== b.length) {
        return false;
    }
    const keys = ownKeys(a, strict);
    const others = ownKeys(b, strict);
    if (keys.length !== others.length) {
        return false;
    }
    for (const name of keys) {
        if (!Object.prototype.propertyIsEnumerable.call(b, name) || !deepEqual(a[name], b[name], strict, memo)) {
            return false;
        }
    }
    return true;
}

export const isDeepStrictEqual = (a, b) => deepEqual(a, b, true, new Map());
// what node:assert compares with where it is not strict
export const __isDeepEqual = (a, b) => deepEqual(a, b, false, new Map());

// eslint-disable-next-line no-control-regex
const ANSI = /[\u001B\u009B][[\]()#;?]*(?:(?:(?:(?:;[-a-zA-Z\d\/#&.:=?%@~_]+)*|[a-zA-Z\d]+(?:;[-a-zA-Z\d\/#&.:=?%@~_]*)*)?\u0007)|(?:(?:\d{1,4}(?:;\d{0,4})*)?[\dA-PR-TZcf-ntqry=><~]))/g;
export const stripVTControlCharacters = (text) => String(text).replace(ANSI, "");

export const toUSVString = (text) => String(text).toWellFormed();

// the checks of old, which packages written for earlier releases of Node.js call
export const isArray = Array.isArray;
export const isBoolean = (value) => typeof value === "boolean";
export const isNull = (value) => value === null;
export const isNullOrUndefined = (value) => value === null || value === undefined;
export const isNumber = (value) => typeof value === "number";
export const isString = (value) => typeof value === "string";
export const isSymbol = (value) => typeof value === "symbol";
export const isUndefined = (value) => value === undefined;
export const isObject = (value) => value !== null && typeof value === "object";
export const isFunction = (value) => typeof value === "function";
export const isPrimitive = (value) => value === null || (typeof value !== "object" && typeof value !== "function");
export const isError = isNativeError;
export { isDate, isRegExp };

export const TextEncoder = globalThis.TextEncoder;
export const TextDecoder = globalThis.TextDecoder;

export const parseArgs = () => unsupported("parseArgs");
export const styleText = () => unsupported("styleText");
export const getSystemErrorName = () => unsupported("getSystemErrorName");
export const getSystemErrorMap = () => unsupported("getSystemErrorMap");
export const getCallSites = () => unsupported("getCallSites");
export const transferableAbortController = () => unsupported("transferableAbortController");
export const transferableAbortSignal = () => unsupported("transferableAbortSignal");
export const parseEnv = () => unsupported("parseEnv");
export const aborted = () => unsupported("aborted");

export default {
    types, inspect, format, formatWithOptions, promisify, callbackify, inherits, deprecate, debuglog, debug, isDeepStrictEqual, stripVTControlCharacters,
    toUSVString, isArray, isBoolean, isNull, isNullOrUndefined, isNumber, isString, isSymbol, isUndefined, isObject, isFunction, isPrimitive, isError,
    isDate, isRegExp, TextEncoder, TextDecoder, parseArgs, styleText, getSystemErrorName, getSystemErrorMap, getCallSites, transferableAbortController,
    transferableAbortSignal, parseEnv, aborted
};
