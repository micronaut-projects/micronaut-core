// The module node:path, written for this run time, for paths with a forward slash, which is what the module is on
// every system but Windows. What Node.js has and this module has not throws an error that says so.
const unsupported = (name) => {
    throw new Error("node:path has no " + name + " in Micronaut: the module is a subset written for the run time, with the paths of POSIX only");
};

const text = (value, name) => {
    if (typeof value !== "string") {
        throw new TypeError("The \"" + name + "\" argument must be of type string. Received " + (value === null ? "null" : typeof value));
    }
    return value;
};

// Resolves the . and .. segments of a path that has no slash at its start
const segments = (path, allowAbove) => {
    const kept = [];
    for (const segment of path.split("/")) {
        if (segment === "" || segment === ".") {
            continue;
        }
        if (segment === "..") {
            if (kept.length > 0 && kept[kept.length - 1] !== "..") {
                kept.pop();
            } else if (allowAbove) {
                kept.push("..");
            }
        } else {
            kept.push(segment);
        }
    }
    return kept.join("/");
};

export const sep = "/";
export const delimiter = ":";

export const isAbsolute = (path) => text(path, "path").startsWith("/");

export const normalize = (path) => {
    text(path, "path");
    if (path.length === 0) {
        return ".";
    }
    const absolute = path.startsWith("/");
    let normalized = segments(path, !absolute);
    if (normalized.length === 0) {
        return absolute ? "/" : path.endsWith("/") ? "./" : ".";
    }
    if (path.endsWith("/")) {
        normalized += "/";
    }
    return absolute ? "/" + normalized : normalized;
};

export const join = (...paths) => {
    const given = paths.map((path) => text(path, "path")).filter((path) => path.length > 0);
    return given.length === 0 ? "." : normalize(given.join("/"));
};

export const resolve = (...paths) => {
    let resolved = "";
    for (let i = paths.length - 1; i >= 0 && !resolved.startsWith("/"); i--) {
        const path = text(paths[i], "paths[" + i + "]");
        if (path.length > 0) {
            resolved = resolved.length === 0 ? path : path + "/" + resolved;
        }
    }
    if (!resolved.startsWith("/")) {
        // the working directory of the JVM, which is a path of POSIX but on Windows: the module has no paths of
        // Windows, and says so rather than make a path of POSIX of one, which would name no file
        const directory = globalThis.process?.cwd?.() ?? "/";
        if (!directory.startsWith("/")) {
            throw new Error("node:path resolves " + JSON.stringify(resolved) + " against the working directory " + JSON.stringify(directory)
                + ", which is no path of POSIX: the module is a subset written for the run time, with the paths of POSIX only. Resolve an absolute path, one that starts with /");
        }
        resolved = resolved.length === 0 ? directory : directory + "/" + resolved;
    }
    const normalized = segments(resolved, false);
    return "/" + normalized;
};

export const relative = (from, to) => {
    const start = resolve(text(from, "from"));
    const end = resolve(text(to, "to"));
    if (start === end) {
        return "";
    }
    const left = start.split("/").filter((segment) => segment.length > 0);
    const right = end.split("/").filter((segment) => segment.length > 0);
    let shared = 0;
    while (shared < left.length && shared < right.length && left[shared] === right[shared]) {
        shared++;
    }
    return [...left.slice(shared).map(() => ".."), ...right.slice(shared)].join("/");
};

export const dirname = (path) => {
    text(path, "path");
    if (path.length === 0) {
        return ".";
    }
    let end = path.length;
    while (end > 1 && path[end - 1] === "/") {
        end--;
    }
    const slash = path.lastIndexOf("/", end - 1);
    if (slash < 0) {
        return ".";
    }
    let last = slash;
    while (last > 0 && path[last - 1] === "/") {
        last--;
    }
    return last === 0 ? (path.startsWith("//") && slash === 1 ? "//" : "/") : path.slice(0, last);
};

export const basename = (path, suffix = undefined) => {
    text(path, "path");
    if (suffix !== undefined) {
        text(suffix, "suffix");
    }
    let end = path.length;
    while (end > 0 && path[end - 1] === "/") {
        end--;
    }
    const base = path.slice(path.lastIndexOf("/", end - 1) + 1, end);
    return suffix !== undefined && suffix.length > 0 && base !== suffix && base.endsWith(suffix) ? base.slice(0, base.length - suffix.length) : base;
};

export const extname = (path) => {
    const base = basename(path);
    const dot = base.lastIndexOf(".");
    // a name that begins with its only dot, and the names . and .., have no extension
    return dot <= 0 || base === ".." ? "" : base.slice(dot);
};

export const parse = (path) => {
    text(path, "path");
    const root = path.startsWith("/") ? "/" : "";
    const base = basename(path);
    const ext = extname(path);
    let end = path.length;
    while (end > 0 && path[end - 1] === "/") {
        end--;
    }
    const slash = path.lastIndexOf("/", end - 1);
    let dir = slash < 0 ? "" : path.slice(0, slash);
    while (dir.length > 1 && dir.endsWith("/")) {
        dir = dir.slice(0, -1);
    }
    if (slash === 0) {
        dir = "/";
    }
    return { root, dir, base, ext, name: ext.length > 0 ? base.slice(0, base.length - ext.length) : base };
};

export const format = (path) => {
    if (path === null || typeof path !== "object") {
        throw new TypeError("The \"pathObject\" argument must be of type object. Received " + (path === null ? "null" : typeof path));
    }
    const dir = path.dir || path.root;
    const ext = path.ext ? (path.ext.startsWith(".") ? path.ext : "." + path.ext) : "";
    const base = path.base || (path.name || "") + ext;
    return !dir ? base : dir === path.root ? dir + base : dir + "/" + base;
};

export const toNamespacedPath = (path) => path;
export const matchesGlob = () => unsupported("matchesGlob");

// the paths of Windows are not written: whatever is read of them says so
export const win32 = new Proxy({}, {
    get(ignored, name) {
        return typeof name === "symbol" ? undefined : unsupported("win32." + name);
    }
});

export const posix = { sep, delimiter, isAbsolute, normalize, join, resolve, relative, dirname, basename, extname, parse, format, toNamespacedPath, matchesGlob, win32 };
posix.posix = posix;

export default posix;
