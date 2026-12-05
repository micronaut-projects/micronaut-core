// The Java object that stands for a JavaScript object is kept beside the object and not in it: the object is left as
// the application made it, a frozen one too, and what is kept goes when the object does.
(function () {
    const known = new WeakMap();
    return {
        get(object) {
            return object === null || typeof object !== "object" ? undefined : known.get(object);
        },
        set(object, java) {
            if (!known.has(object)) {
                known.set(object, java);
            }
        },
    };
})()
