// GraalJS gives a Java object a prototype of its own, which is where a member the object does not have is looked up.
// There are two: one for a Java object that implements a functional interface, which JavaScript sees as a function
// and which some publishers of Reactor are, and one for any other. A `then` there makes a stage awaitable whichever
// Java call returned it, and an async iterator makes a publisher the subject of `for await`. Both are getters that
// answer undefined for any other Java object, so that only stages and publishers are awaitable or iterable. Objects
// of JavaScript itself are not touched.
(samples, isAwaitable, toPromise, isPublisher, subscribe, isStandIn, standsFor, readElsewhere) => {
    const iterate = (publisher) => () => {
        const subscription = subscribe(publisher);
        return {
            next: () => new Promise((resolve, reject) => subscription.request(
                (value) => resolve({ value, done: false }),
                () => resolve({ value: undefined, done: true }),
                reject)),
            return: (value) => {
                subscription.cancel();
                return Promise.resolve({ value, done: true });
            },
            [Symbol.asyncIterator]() {
                return this;
            }
        };
    };
    let installed = 0;
    for (const sample of samples) {
        const prototype = Object.getPrototypeOf(sample);
        if (prototype === null || prototype === Object.prototype || prototype === Function.prototype || Object.hasOwn(prototype, 'then')) {
            continue;
        }
        Object.defineProperty(prototype, 'then', {
            configurable: true,
            get() {
                if (!isAwaitable(this)) {
                    return undefined;
                }
                const awaitable = this;
                return (onFulfilled, onRejected) => toPromise(awaitable).then(onFulfilled, onRejected);
            }
        });
        Object.defineProperty(prototype, Symbol.asyncIterator, {
            configurable: true,
            get() {
                return isPublisher(this) ? iterate(this) : undefined;
            }
        });
        // A member the Java object does not have is looked up here next. Where the Java object is the copy
        // of an object of a data class, or the Java object of a bean, which a Java method handed over as it
        // is, the member is read from the object TypeScript has for it: response.body().title reads the
        // title, though the body arrived as Java has it. The engine asks only when it reads: an assignment
        // goes to the Java object, which refuses it.
        Object.setPrototypeOf(prototype, new Proxy(Object.getPrototypeOf(prototype), {
            get(target, key, receiver) {
                if (typeof key === 'string' && isStandIn(receiver)) {
                    const object = standsFor(receiver);
                    if (object === null || object === undefined) {
                        // the one object of the bean lives on another loop, which reads the field
                        return readElsewhere(receiver, key);
                    }
                    const member = object[key];
                    return typeof member === 'function' ? member.bind(object) : member;
                }
                return Reflect.get(target, key, receiver);
            }
        }));
        installed++;
    }
    return installed;
}
