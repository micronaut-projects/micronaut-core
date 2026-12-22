// A declared annotation does nothing when it runs, as an annotation of the Java API: the build read both from the
// source. Applied, it receives a class, or a target and a key; called, it receives its members or nothing.
const decorator = () => undefined;
const declared = (...args) => args.length >= 2 || typeof args[0] === "function" ? undefined : decorator;
// each declared annotation is a function of its own, which the module that declares it names by its Java type
export const annotation = () => (...args) => declared(...args);
export const annotated = () => undefined;
// a Java interface the build wrote, which its module names; nothing calls it
export const javaInterface = () => () => {
    throw new TypeError("A Java interface that TypeScript declares is a class to Java, and no function");
};
export const provided = () => {
    throw new Error("This method is provided by the framework, which has not implemented it: its class is not a bean the framework completes");
};
// A parameter that a schema checks. The decorator of a parameter is handed neither the method nor a way to
// replace it, so the methods of a class are replaced once its module has been evaluated, in the first
// microtask after it, and before that where Java creates an object of a class: see JsBean.
const checks = new Map();
const applyChecks = () => {
    const pending = Array.from(checks);
    checks.clear();
    for (const [prototype, methods] of pending) {
        for (const [method, checked] of methods) {
            check(prototype, method, checked);
        }
    }
};
const AsyncFunction = (async () => {}).constructor;
// the names of the parameters of a method, read from its source: what a failure names the value by
const parameterNames = (method) => {
    const names = [];
    try {
        const source = Function.prototype.toString.call(method);
        let depth = 0, quote = "", start = -1, top = true;
        for (let i = source.indexOf("("); i >= 0 && i < source.length; i++) {
            const c = source[i];
            if (quote) {
                if (c === "\\") i++; else if (c === quote) quote = "";
            } else if (c === '"' || c === "'" || c === "`") {
                quote = c;
            } else if (c === "(" || c === "[" || c === "{") {
                if (depth++ === 0) { start = i + 1; top = true; }
            } else if (c === ")" || c === "]" || c === "}") {
                if (--depth === 0) { if (top) names.push(source.slice(start, i)); break; }
            } else if (c === "," && depth === 1) {
                names.push(source.slice(start, i)); start = i + 1;
            }
        }
    } catch (ignored) {
        // a failure then names the value by its place
    }
    return names.map((text) => /^\s*(?:\.\.\.)?\s*([A-Za-z_$][\w$]*)/.exec(text)?.[1]);
};
// where in the value an issue is: lines[0].sku
const place = (parameter, issue) => {
    let text = parameter;
    for (const part of issue.path ?? []) {
        const key = typeof part === "object" && part !== null ? part.key : part;
        text += typeof key === "number" ? `[${key}]` : text === "" ? String(key) : `.${String(key)}`;
    }
    return text;
};
const settle = (owner, name, parameter, result, args, index) => {
    if (result.issues) {
        const issues = Array.from(result.issues);
        globalThis.__micronautCheckFailed(`${owner}.${name}`, issues.map((issue) => place(parameter, issue)), issues.map((issue) => String(issue.message)));
    }
    args[index] = result.value;
};
const check = (prototype, name, checked) => {
    const original = prototype[name];
    if (typeof original !== "function") {
        return;
    }
    const names = parameterNames(original);
    const owner = prototype.constructor?.name ?? "";
    const waits = original instanceof AsyncFunction;
    const replaced = function (...args) {
        let pending;
        try {
            for (const [index, standard] of checked) {
                const parameter = names[index] ?? `argument ${index + 1}`;
                const result = standard.validate(args[index]);
                if (result !== null && typeof result === "object" && typeof result.then === "function") {
                    if (!waits) {
                        throw new TypeError(`The schema that checks the parameter ${parameter} of ${owner}.${name} answers with a promise: declare the method async`);
                    }
                    (pending ??= []).push(Promise.resolve(result).then((settled) => settle(owner, name, parameter, settled, args, index)));
                } else {
                    settle(owner, name, parameter, result, args, index);
                }
            }
        } catch (e) {
            // the call has failed, and nobody waits for the checks that are under way
            pending?.forEach((check) => check.catch(() => undefined));
            throw e;
        }
        return pending ? Promise.all(pending).then(() => original.apply(this, args)) : original.apply(this, args);
    };
    Object.defineProperty(replaced, "name", { value: name });
    Object.defineProperty(prototype, name, { ...Object.getOwnPropertyDescriptor(prototype, name), value: replaced });
};
// A logger with a name, whose lines have fields. Without a logging system the lines go to the console.
const LEVELS = ["error", "warn", "info", "debug", "trace"];
export class Logger {
    #logger;
    #fields;
    constructor(name, fields) {
        if (typeof name !== "string" || name === "") {
            throw new TypeError('A logger is created with its name, such as new Logger("shop.orders")');
        }
        this.name = name;
        this.#fields = fields == null ? null : Object.freeze({ ...fields });
        this.#logger = globalThis.__micronautLog?.logger(name);
    }
    get fields() {
        return this.#fields ?? Object.freeze({});
    }
    with(fields) {
        return new Logger(this.name, { ...this.#fields, ...fields });
    }
    isEnabled(level) {
        const index = LEVELS.indexOf(level);
        if (index < 0) {
            throw new TypeError("A level is one of " + LEVELS.join(", ") + ", and not " + String(level));
        }
        return this.#logger === undefined || globalThis.__micronautLog.enabled(index, this.#logger);
    }
    #line(level, message, fields, error) {
        const log = globalThis.__micronautLog;
        if (this.#logger !== undefined && !log.enabled(level, this.#logger)) {
            return;
        }
        if (fields instanceof Error) {
            error = fields;
            fields = undefined;
        }
        const text = String(typeof message === "function" ? message() : message);
        const all = this.#fields === null ? fields : fields == null ? this.#fields : { ...this.#fields, ...fields };
        if (this.#logger !== undefined) {
            log.line(level, this.#logger, text, all ?? null, error ?? null);
        } else {
            const rest = [];
            if (all != null) {
                rest.push(all);
            }
            if (error != null) {
                rest.push(error);
            }
            console[LEVELS[level]](this.name + ": " + text, ...rest);
        }
    }
    error(message, fields, error) {
        this.#line(0, message, fields, error);
    }
    warn(message, fields, error) {
        this.#line(1, message, fields, error);
    }
    info(message, fields, error) {
        this.#line(2, message, fields, error);
    }
    debug(message, fields, error) {
        this.#line(3, message, fields, error);
    }
    trace(message, fields, error) {
        this.#line(4, message, fields, error);
    }
}
export const Checked = (schema) => {
    const standard = schema?.["~standard"];
    if (typeof standard?.validate !== "function") {
        throw new TypeError('Checked takes a Standard Schema: an object whose property "~standard" has a validate function, as a schema of Zod, Valibot or ArkType is');
    }
    return (target, name, index) => {
        if (typeof name !== "string" || typeof index !== "number" || typeof target === "function") {
            throw new TypeError("Checked is written on a parameter of a method of a class that is not static");
        }
        if (checks.size === 0) {
            if (globalThis.__micronautChecks === undefined) {
                Object.defineProperty(globalThis, "__micronautChecks", { value: applyChecks });
            }
            Promise.resolve().then(applyChecks);
        }
        let methods = checks.get(target);
        if (methods === undefined) {
            checks.set(target, methods = new Map());
        }
        let checked = methods.get(name);
        if (checked === undefined) {
            methods.set(name, checked = []);
        }
        checked.push([index, standard]);
    };
};
