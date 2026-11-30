// Makes what a call of a bean returns awaitable: a stage of Java is given a then that waits for the stage on this
// thread. GraalJS gives a Java object a prototype of its own, which is where the member is looked up.
(samples, isStage, settle) => {
    for (const sample of samples) {
        const prototype = Object.getPrototypeOf(sample);
        if (prototype === null || prototype === Object.prototype || prototype === Function.prototype || Object.hasOwn(prototype, 'then')) {
            continue;
        }
        Object.defineProperty(prototype, 'then', {
            configurable: true,
            get() {
                if (!isStage(this)) {
                    return undefined;
                }
                const stage = this;
                return (onFulfilled, onRejected) => new Promise((resolve, reject) => settle(stage, resolve, reject)).then(onFulfilled, onRejected);
            }
        });
    }
}
