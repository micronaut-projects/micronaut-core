// The module node:assert, written for this run time: the assertions of Node.js, which throw an AssertionError that
// holds what was compared. What Node.js has and this module has not throws an error that says so.
import { inspect, isDeepStrictEqual, __isDeepEqual } from "node:util";

const unsupported = (name) => {
    throw new Error("node:assert has no " + name + " in Micronaut: the module is a subset written for the run time, and there is no Node.js");
};

const shown = (value) => inspect(value, { depth: 4, breakLength: Infinity, sorted: true });

export class AssertionError extends Error {
    constructor(options) {
        if (options === null || typeof options !== "object") {
            throw new TypeError("The \"options\" argument must be of type object. Received " + (options === null ? "null" : typeof options));
        }
        const { message, actual, expected, operator } = options;
        super(message !== undefined ? String(message) : shown(actual) + " " + operator + " " + shown(expected));
        this.name = "AssertionError";
        this.code = "ERR_ASSERTION";
        this.generatedMessage = message === undefined;
        this.actual = actual;
        this.expected = expected;
        this.operator = operator;
    }
}

const fails = (actual, expected, message, operator, generated) => {
    if (message instanceof Error) {
        throw message;
    }
    const error = new AssertionError({ message: message ?? generated, actual, expected, operator });
    error.generatedMessage = message === undefined;
    throw error;
};

const compared = (label, actual, expected) => label + "\n\n" + shown(actual) + "\n\nshould equal\n\n" + shown(expected);

const truthy = (name) => function (value, message = undefined) {
    if (!value) {
        fails(value, true, arguments.length === 0 ? "No value argument passed to `" + name + "()`" : message, "==",
            "The expression evaluated to a falsy value:\n\n  " + name + "(" + shown(value) + ")\n");
    }
};

export const ok = truthy("assert.ok");
const assert = truthy("assert");

// two values that are equal to ==, or both NaN
const loose = (actual, expected) => actual == expected || (actual !== actual && expected !== expected);

export function equal(actual, expected, message = undefined) {
    if (!loose(actual, expected)) {
        fails(actual, expected, message, "==", shown(actual) + " == " + shown(expected));
    }
}

export function notEqual(actual, expected, message = undefined) {
    if (loose(actual, expected)) {
        fails(actual, expected, message, "!=", shown(actual) + " != " + shown(expected));
    }
}

export function strictEqual(actual, expected, message = undefined) {
    if (!Object.is(actual, expected)) {
        fails(actual, expected, message, "strictEqual", "Expected values to be strictly equal:\n\n" + shown(actual) + " !== " + shown(expected) + "\n");
    }
}

export function notStrictEqual(actual, expected, message = undefined) {
    if (Object.is(actual, expected)) {
        fails(actual, expected, message, "notStrictEqual", "Expected \"actual\" to be strictly unequal to: " + shown(expected));
    }
}

export function deepEqual(actual, expected, message = undefined) {
    if (!__isDeepEqual(actual, expected)) {
        fails(actual, expected, message, "deepEqual", compared("Expected values to be loosely deep-equal:", actual, expected));
    }
}

export function notDeepEqual(actual, expected, message = undefined) {
    if (__isDeepEqual(actual, expected)) {
        fails(actual, expected, message, "notDeepEqual", "Expected \"actual\" not to be loosely deep-equal to: " + shown(expected));
    }
}

export function deepStrictEqual(actual, expected, message = undefined) {
    if (!isDeepStrictEqual(actual, expected)) {
        fails(actual, expected, message, "deepStrictEqual", compared("Expected values to be strictly deep-equal:", actual, expected));
    }
}

export function notDeepStrictEqual(actual, expected, message = undefined) {
    if (isDeepStrictEqual(actual, expected)) {
        fails(actual, expected, message, "notDeepStrictEqual", "Expected \"actual\" not to be strictly deep-equal to: " + shown(expected));
    }
}

export function fail(message = "Failed") {
    if (message instanceof Error) {
        throw message;
    }
    const error = new AssertionError({ message, operator: "fail" });
    error.generatedMessage = arguments.length === 0;
    throw error;
}

export function ifError(value) {
    if (value !== null && value !== undefined) {
        const error = new AssertionError({
            message: "ifError got unwanted exception: " + (value instanceof Error ? value.message : shown(value)), actual: value, expected: null, operator: "ifError"
        });
        error.generatedMessage = true;
        throw error;
    }
}

const matches = (wanted, operator, generated) => function (text, pattern, message = undefined) {
    if (!(pattern instanceof RegExp)) {
        throw new TypeError("The \"regexp\" argument must be an instance of RegExp");
    }
    if (typeof text !== "string" || pattern.test(text) !== wanted) {
        fails(text, pattern, message, operator, typeof text !== "string" ? "The \"string\" argument must be of type string. Received type " + typeof text
            : generated + " " + shown(pattern) + ". Input:\n\n" + shown(text) + "\n");
    }
};

export const match = matches(true, "match", "The input did not match the regular expression");
export const doesNotMatch = matches(false, "doesNotMatch", "The input was expected to not match the regular expression");

// A type of Java, as Java.type gives it, which an exception of Java thrown into JavaScript is an instance of
const isJavaType = (value) => typeof Java !== "undefined" && typeof Java.isType === "function" && Java.isType(value);

// A class, which is not called but asked whether what was thrown is one of its instances: an error class, a class
// written with the keyword, or a type of Java. Node.js calls a class that is no error class, which throws.
const isClass = (value) => {
    if (isJavaType(value)) {
        return true;
    }
    if (typeof value !== "function") {
        return false;
    }
    if (value === Error || Object.prototype.isPrototypeOf.call(Error, value)) {
        return true;
    }
    try {
        return /^class\b/.test(Function.prototype.toString.call(value));
    } catch (e) {
        return false;
    }
};
const className = (type) => (isJavaType(type) ? Java.typeName(type) : type.name) || "anonymous";
// the name of the class of what was thrown: of an error, or of an exception of Java, which is no instance of an error class
const thrownName = (thrown) => {
    try {
        if (typeof Java !== "undefined" && typeof Java.isJavaObject === "function" && Java.isJavaObject(thrown)) {
            return String(thrown.getClass().getName());
        }
    } catch (e) {
        // a class that cannot be asked for is no name
    }
    return thrown instanceof Error ? thrown.constructor?.name || thrown.name : undefined;
};

// Whether what was thrown is what was expected: an error of a class, one a pattern matches, one a function accepts,
// or one with the properties of an object
const expectedError = (thrown, expected, message, operator) => {
    if (expected === undefined) {
        return;
    }
    if (expected instanceof RegExp) {
        if (!expected.test(String(thrown))) {
            fails(thrown, expected, message, operator, "The input did not match the regular expression " + shown(expected) + ". Input:\n\n" + shown(String(thrown)) + "\n");
        }
        return;
    }
    if (isClass(expected)) {
        if (!(thrown instanceof expected)) {
            // as Node.js words it for a class of errors
            const name = thrownName(thrown);
            fails(thrown, expected, message, operator, "The error is expected to be an instance of \"" + className(expected) + "\". Received "
                + (name === undefined ? "\"" + shown(thrown) + "\"" : (name === className(expected) ? "an error with identical name but a different prototype." : "\"" + name + "\""))
                + (thrown instanceof Error && thrown.message ? "\n\nError message:\n\n" + thrown.message : ""));
        }
        return;
    }
    if (typeof expected === "function") {
        if (expected.prototype !== undefined && thrown instanceof expected) {
            return;
        }
        const accepted = expected.call({}, thrown);
        if (accepted !== true) {
            fails(thrown, expected, message, operator, "The " + (expected.name ? "\"" + expected.name + "\" " : "")
                + "validation function is expected to return \"true\". Received " + shown(accepted) + "\n\nCaught error:\n\n" + shown(thrown));
        }
        return;
    }
    if (expected !== null && typeof expected === "object") {
        for (const name of Object.keys(expected)) {
            const wanted = expected[name];
            const found = thrown?.[name];
            const same = wanted instanceof RegExp && typeof found === "string" ? wanted.test(found) : isDeepStrictEqual(found, wanted);
            if (!same) {
                fails(thrown, expected, message, operator, compared("Expected values to be strictly deep-equal:", { [name]: found }, { [name]: wanted }));
            }
        }
        return;
    }
    throw new TypeError("The \"expected\" argument must be of type function or an instance of Error, RegExp, or Object");
};

const split = (expected, message) => typeof expected === "string" ? [undefined, expected] : [expected, message];
const named = (wanted) => isJavaType(wanted) ? " (" + className(wanted) + ")." : typeof wanted === "function" && wanted.name ? " (" + wanted.name + ")." : ".";
const unwanted = (e, wanted) => wanted === undefined || ((typeof wanted === "function" || isJavaType(wanted)) && e instanceof wanted)
    || (wanted instanceof RegExp && wanted.test(String(e)));

const called = (block) => {
    if (typeof block !== "function") {
        throw new TypeError("The \"fn\" argument must be of type function. Received " + (block === null ? "null" : typeof block));
    }
    try {
        block();
        return undefined;
    } catch (e) {
        return { error: e };
    }
};

export function throws(block, expected = undefined, message = undefined) {
    const [wanted, text] = split(expected, message);
    const thrown = called(block);
    if (thrown === undefined) {
        fails(undefined, wanted, text, "throws", "Missing expected exception" + named(wanted));
    }
    expectedError(thrown.error, wanted, text, "throws");
}

export function doesNotThrow(block, expected = undefined, message = undefined) {
    const [wanted, text] = split(expected, message);
    const thrown = called(block);
    if (thrown !== undefined) {
        if (unwanted(thrown.error, wanted)) {
            fails(thrown.error, wanted, text, "doesNotThrow", "Got unwanted exception.\nActual message: \"" + (thrown.error?.message ?? thrown.error) + "\"");
        }
        throw thrown.error;
    }
}

const settled = async (promiseOrBlock) => {
    const promise = typeof promiseOrBlock === "function" ? promiseOrBlock() : promiseOrBlock;
    if (promise === null || typeof promise?.then !== "function") {
        throw new TypeError("The \"promiseFn\" argument must be of type function or an instance of Promise");
    }
    try {
        await promise;
        return undefined;
    } catch (e) {
        return { error: e };
    }
};

export async function rejects(promiseOrBlock, expected = undefined, message = undefined) {
    const [wanted, text] = split(expected, message);
    const thrown = await settled(promiseOrBlock);
    if (thrown === undefined) {
        fails(undefined, wanted, text, "rejects", "Missing expected rejection" + named(wanted));
    }
    expectedError(thrown.error, wanted, text, "rejects");
}

export async function doesNotReject(promiseOrBlock, expected = undefined, message = undefined) {
    const [wanted, text] = split(expected, message);
    const thrown = await settled(promiseOrBlock);
    if (thrown !== undefined) {
        if (unwanted(thrown.error, wanted)) {
            fails(thrown.error, wanted, text, "doesNotReject", "Got unwanted rejection.\nActual message: \"" + (thrown.error?.message ?? thrown.error) + "\"");
        }
        throw thrown.error;
    }
}

export const CallTracker = function () {
    unsupported("CallTracker");
};
export const partialDeepStrictEqual = () => unsupported("partialDeepStrictEqual");

const members = { ok, fail, ifError, match, doesNotMatch, throws, doesNotThrow, rejects, doesNotReject, AssertionError, CallTracker, partialDeepStrictEqual };

// the assertions with those that compare loosely replaced by the strict ones
export const strict = Object.assign(truthy("assert"), members, {
    equal: strictEqual, notEqual: notStrictEqual, deepEqual: deepStrictEqual, notDeepEqual: notDeepStrictEqual,
    strictEqual, notStrictEqual, deepStrictEqual, notDeepStrictEqual
});
strict.strict = strict;

Object.assign(assert, members, { equal, notEqual, deepEqual, notDeepEqual, strictEqual, notStrictEqual, deepStrictEqual, notDeepStrictEqual, strict });

export default assert;
