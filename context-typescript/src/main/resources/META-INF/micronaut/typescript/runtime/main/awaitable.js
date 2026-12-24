// Makes what a call of a bean returns awaitable: a stage of Java is given the then, catch and finally of a promise that
// waits for the stage on this thread. GraalJS gives a Java object a prototype of its own, which is where the member is looked up.
(samples, isStage, settle) => {
    for (const sample of samples) {
        const prototype = Object.getPrototypeOf(sample);
        if (prototype === null || prototype === Object.prototype || prototype === Function.prototype || Object.hasOwn(prototype, 'then')) {
            continue;
        }
        for (const name of ['then', 'catch', 'finally']) {
            Object.defineProperty(prototype, name, {
                configurable: true,
                get() {
                    if (!isStage(this)) {
                        return undefined;
                    }
                    const stage = this;
                    return (...callbacks) => new Promise((resolve, reject) => settle(stage, resolve, reject))[name](...callbacks);
                }
            });
        }
    }
}
