// What the build writes calls of into a module, see JsPlatformInstaller and JsPropagation in Java, where there is no
// application. Given what answers the first item of a publisher of Java as a stage, and anything else as it is.
(single) => {
    // nothing else runs between an await and what follows it, so there is no context to bring back
    globalThis.__micronautContext = () => null;
    globalThis.__micronautResume = () => null;
    globalThis.__micronautValue = (value) => value;
    globalThis.__micronautTurns = (iterable) => iterable;
    globalThis.__micronautSingle = single;
    globalThis.__micronautCaught = (error) => error;
    // what a class extends in place of a Java class: the module may name such a class, and creates no object of it
    globalThis.__micronautJavaBase = () => function () {
        throw new Error(`An object of ${new.target.name}, which extends a Java class, belongs to an event loop, and main.ts runs before there is one: ask the context it starts for the bean`);
    };
}
