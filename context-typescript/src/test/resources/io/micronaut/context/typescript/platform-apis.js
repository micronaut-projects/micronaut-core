export class PlatformApis {
    process(name) {
        const before = process.env[name];
        const count = Object.keys(process.env).length;
        process.env.MICRONAUT_TEST_ASSIGNED = "assigned";
        return JSON.stringify({
            type: typeof process,
            tag: Object.prototype.toString.call(process),
            value: before,
            count,
            assigned: process.env.MICRONAUT_TEST_ASSIGNED,
            missing: process.env.MICRONAUT_TEST_NOT_SET === undefined,
            platform: process.platform,
            arch: process.arch,
            pid: process.pid,
            cwd: process.cwd(),
            // nothing says that this is Node.js
            node: [typeof process.versions.node, typeof process.version, typeof process.argv, typeof process.exit, typeof process.nextTick, typeof process.stdout,
                typeof require, typeof module, typeof Buffer, typeof global],
            graalvm: typeof process.versions.graalvm
        });
    }

    where() {
        return JSON.stringify({ self: self === globalThis, agent: navigator.userAgent, navigator: Object.prototype.toString.call(navigator) });
    }

    report() {
        reportError(new RangeError("reported"));
        return "reported";
    }

    console() {
        console.log("hello %s, %d items", "world", 3, { a: 1 }, [1, "two"]);
        console.info("info", new Map([["k", 1]]));
        console.debug("debug %o", "quoted");
        console.warn("warn", null, undefined, 1n);
        console.error("error %j", { broken: true });
        console.assert(1 === 1, "not logged");
        console.assert(false, "failed %s", "check");
        console.assert(false);
        console.count();
        console.count();
        console.count("named");
        console.countReset();
        console.count();
        console.group("group");
        console.log("inner\nlines");
        console.groupCollapsed();
        console.warn("deeper");
        console.groupEnd();
        console.groupEnd();
        console.log("outer");
        console.dir({ a: { b: { c: {} } } }, { depth: 0 });
        console.table([1, 2]);
        console.timeEnd("never started");
        console.log();
        console.log("%s", { toString: () => "own text" });
        return Object.prototype.toString.call(console);
    }

    trace() {
        const here = () => console.trace("where %s", "am I");
        here();
        return "traced";
    }

    async timer() {
        console.time("work");
        await new Promise((resolve) => setTimeout(resolve, 5));
        console.timeLog("work", "half");
        console.timeEnd("work");
        return "timed";
    }

    quiet() {
        let formatted = 0;
        const costly = {
            toString() {
                formatted++;
                return "costly";
            }
        };
        console.debug("%s", costly);
        console.trace("%s", costly);
        console.warn("%s", costly);
        return formatted;
    }

    globals(names) {
        const found = {};
        for (const name of JSON.parse(names)) {
            let value = globalThis;
            for (const part of name.split(".")) {
                value = value === undefined || value === null ? undefined : value[part];
            }
            found[name] = typeof value;
        }
        return JSON.stringify(found);
    }
}
