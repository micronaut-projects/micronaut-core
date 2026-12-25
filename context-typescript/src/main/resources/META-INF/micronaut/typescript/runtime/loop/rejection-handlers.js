// A function that has the handler of a rejected promise handed what a catch block is handed. The build writes a call
// into every catch block, which gives the error of a class of TypeScript where Java threw its exception. A handler
// is no catch block, so a function handed to then for the rejection goes through the same call. A handler given to
// catch is one, since catch calls then; an await is not, since a block catches what it throws. It takes that call,
// and what is told of each promise that is given a handler, see unhandled-rejections.js.
(caught, handled) => {
    const original = Promise.prototype.then;
    Object.defineProperty(Promise.prototype, "then", {
        configurable: true,
        writable: true,
        value: function then(onFulfilled, onRejected) {
            handled(this);
            return Reflect.apply(original, this, [onFulfilled, typeof onRejected === "function" ? (reason) => onRejected(caught(reason)) : onRejected]);
        }
    });
}
