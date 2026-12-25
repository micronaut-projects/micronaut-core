// GraalJS gives a Java object a prototype of its own, which is where a member the object does not have is looked up.
// There are three: one for a Java object that implements a functional interface, which JavaScript sees as a function
// and which some publishers of Reactor are, one for a Java object that is iterable and no list, as a publisher of
// Reactor that is its own queue is, and one for any other. A `then` there makes a stage awaitable whichever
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
    // A member of the object TypeScript has for a Java object, which a Java method handed over as it is
    const readStandIn = (java, key) => {
        const object = standsFor(java);
        if (object === null || object === undefined) {
            // the one object of the bean lives on another loop, which reads the field
            return readElsewhere(java, key);
        }
        const member = object[key];
        return typeof member === 'function' ? member.bind(object) : member;
    };
    // The members of an error class are read from its Java exception too. The engine gives every exception the prototype
    // of Error, and that one takes no proxy, so a member gets an accessor there, which is as if there was none for any
    // other error: it reads undefined, and what is assigned becomes a property of the error itself. Only `in` tells.
    // What every error may have is left as the engine has it: a cause is asked for with `in`, and Java has getCause().
    const known = new Set(['constructor', 'message', 'name', 'stack', 'cause']);
    const expose = (error) => {
        for (let holder = error; holder !== null && holder !== Error.prototype; holder = Object.getPrototypeOf(holder)) {
            for (const key of Object.getOwnPropertyNames(holder)) {
                if (known.has(key)) {
                    continue;
                }
                known.add(key);
                if (key in Error.prototype) {
                    continue;
                }
                Object.defineProperty(Error.prototype, key, {
                    configurable: true,
                    get() {
                        return isStandIn(this) ? readStandIn(this, key) : undefined;
                    },
                    set(value) {
                        Object.defineProperty(this, key, { value, configurable: true, enumerable: true, writable: true });
                    }
                });
            }
        }
    };
    // A method that declares a Java exception is given the exception, which is no object of the error class it stands
    // for: `e instanceof BookNotFound` asks the error, whose members can be read from then on. Every error class has
    // the function from Error.
    const ordinary = Function.prototype[Symbol.hasInstance];
    Object.defineProperty(Error, Symbol.hasInstance, {
        configurable: true,
        value(value) {
            if (ordinary.call(this, value)) {
                return true;
            }
            if (!ordinary.call(Error, value) || !isStandIn(value)) {
                return false;
            }
            const error = standsFor(value);
            if (!ordinary.call(this, error)) {
                return false;
            }
            expose(error);
            return true;
        }
    });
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
        // What a method declares as a promise has these two as well. Java reserves both words, so no Java object has a
        // method of the name; the object TypeScript has for one may, which is asked next.
        for (const name of ['catch', 'finally']) {
            Object.defineProperty(prototype, name, {
                configurable: true,
                get() {
                    if (!isAwaitable(this)) {
                        return Reflect.get(Object.getPrototypeOf(prototype), name, this);
                    }
                    const awaitable = this;
                    return (callback) => toPromise(awaitable)[name](callback);
                }
            });
        }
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
                return typeof key === 'string' && isStandIn(receiver) ? readStandIn(receiver, key) : Reflect.get(target, key, receiver);
            }
        }));
        installed++;
    }
    return installed;
}
