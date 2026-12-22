// A function that has what is read turn by turn, by a `for await` or by the `yield*` of an asynchronous generator, run
// with the context of the function that reads it. The build writes a call of what it answers around what is read. The
// engine asks for a turn while the reading function waits, when that function has let go of its context: an
// asynchronous generator, which keeps the context its first turn is asked for with, would keep the context of whichever
// call the thread last ran. It is given `resume`, which brings a context back and answers what lets go of it, or null
// where the thread had the context already.
(resume) => {
    const within = (context, method, target) => (...args) => {
        const letGo = resume(context);
        if (letGo === null) {
            return Reflect.apply(method, target, args);
        }
        try {
            return Reflect.apply(method, target, args);
        } finally {
            letGo();
        }
    };
    // called with what is read, with what the reading function did to let go of its context, and with that context
    return (iterable, released, context) => {
        // the turns of an array run nothing, and what is no iterable is refused by the engine
        if (iterable === null || iterable === undefined || Array.isArray(iterable)) {
            return iterable;
        }
        // the engine waits for the values of an iterable that is not asynchronous, and so has to see that it is not.
        // Each method is read once, as the engine reads it
        const asynchronous = iterable[Symbol.asyncIterator];
        const isAsynchronous = asynchronous !== null && asynchronous !== undefined;
        const begin = isAsynchronous ? asynchronous : iterable[Symbol.iterator];
        const key = isAsynchronous ? Symbol.asyncIterator : Symbol.iterator;
        if (typeof begin !== "function") {
            // refused by the engine, which has not to ask for it again
            return { [key]: begin };
        }
        return {
            [key]() {
                const iterator = within(context, begin, iterable)();
                if (iterator === null || typeof iterator !== "object" && typeof iterator !== "function") {
                    return iterator;
                }
                const next = iterator.next;
                // absent where the iterator has none, which the engine asks as it ends the loop early
                const optional = (method) => method === null || method === undefined ? undefined : within(context, method, iterator);
                return {
                    next: within(context, next, iterator),
                    get return() {
                        return optional(iterator.return);
                    },
                    get throw() {
                        return optional(iterator.throw);
                    }
                };
            }
        };
    };
}
