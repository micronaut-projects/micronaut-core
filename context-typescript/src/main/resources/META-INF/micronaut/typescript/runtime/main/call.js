// Calls the default export, if it is a function, and says how what it returned settled
(namespace, args, settled) => {
    const main = namespace.default;
    if (typeof main !== 'function') {
        return false;
    }
    Promise.resolve(main(args)).then((value) => settled(true, value), (reason) => settled(false, reason));
    return true;
}
