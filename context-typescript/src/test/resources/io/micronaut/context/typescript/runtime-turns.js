// What the engine asks of an iterable, and when, noted by accessors: the same whether a loop reads the iterable
// itself or what the run time makes of it so that its turns are asked for with a context.
const noted = (log, name, target) => new Proxy(target, {
    get(object, key) {
        log.push(name + "." + String(key));
        const member = object[key];
        return typeof member === "function" ? member.bind(object) : member;
    }
});

const iterables = {
    asynchronous: (log) => {
        let turn = 0;
        return noted(log, "iterable", {
            [Symbol.asyncIterator]: () => noted(log, "iterator", {
                next: async () => ({ value: ++turn, done: turn > 3 }),
                return: async () => ({ done: true })
            })
        });
    },
    synchronous: (log) => {
        let turn = 0;
        return noted(log, "iterable", {
            [Symbol.iterator]: () => noted(log, "iterator", {
                next: () => ({ value: Promise.resolve(++turn), done: turn > 3 })
            })
        });
    },
    noMethod: (log) => noted(log, "iterable", { [Symbol.asyncIterator]: 1 }),
    noIterator: (log) => noted(log, "iterable", { [Symbol.asyncIterator]: () => 1 }),
    nothing: () => null
};

const read = async (log, iterable, until) => {
    try {
        for await (const turn of iterable) {
            log.push("turn " + turn);
            if (turn === until) {
                break;
            }
        }
    } catch (e) {
        log.push(e.name);
    }
};

export class Turns {
    async asked() {
        const seen = {};
        for (const [name, iterable] of Object.entries(iterables)) {
            for (const until of [0, 2]) {
                const itself = [];
                await read(itself, iterable(itself), until);
                const wrapped = [];
                await read(wrapped, __micronautTurns(iterable(wrapped), undefined, __micronautContext()), until);
                seen[name + until] = JSON.stringify(itself) === JSON.stringify(wrapped) ? itself.length : [itself, wrapped];
            }
        }
        return JSON.stringify(seen);
    }
}
