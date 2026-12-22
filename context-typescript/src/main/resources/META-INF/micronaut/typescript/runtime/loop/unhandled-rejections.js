// What tells of a promise that is rejected and that nothing handles, as Node.js does. GraalJS calls a handler, once a
// call from Java has ended and with it the JavaScript it ran, with each promise that was rejected by then and that
// nothing handles yet. That is before Java follows the promise the call returned, which it does next, in the same task
// of the event loop. So a rejection is reported once that task has ended, unless the promise has been given a handler:
// Java and JavaScript alike give it one through then, which tells of it, see rejection-handlers.js. One that is awaited
// in a later task has been reported, as it has on Node.js, and before the callback of any timer or immediate runs.
//
// It takes what reports a failure, and what calls a function once the task that runs has ended. It returns what is told
// of each promise that is given a handler.
(report, afterwards) => {
    const setHandler = globalThis.Graal?.setUnhandledPromiseRejectionHandler;
    if (typeof setHandler !== "function") {
        // the context was created without the option that has the engine tell of rejections
        return () => undefined;
    }
    // the promises that were rejected in the task that runs, each with its reason
    const rejected = new Map();
    const tell = () => {
        const reasons = [...rejected.values()];
        rejected.clear();
        for (const reason of reasons) {
            report(reason);
        }
    };
    setHandler((reason, promise) => {
        rejected.set(promise, reason);
        if (rejected.size === 1) {
            afterwards(tell);
        }
    });
    // the option adds the function to the object of the engine: the application, which could replace the handler with
    // it, has that object without it, as without the option
    const { setUnhandledPromiseRejectionHandler, ...others } = Object.getOwnPropertyDescriptors(globalThis.Graal);
    Object.defineProperty(globalThis, "Graal", { value: Object.defineProperties({}, others) });
    return (promise) => {
        if (rejected.size > 0) {
            rejected.delete(promise);
        }
    };
}
