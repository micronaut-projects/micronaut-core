// What the build writes into a function that waits, see JsPropagation in Java: here nothing else runs between an await and
// what follows it, so there is no context to bring back
globalThis.__micronautContext = () => null;
globalThis.__micronautResume = () => null;
globalThis.__micronautValue = (value) => value;
globalThis.__micronautTurns = (iterable) => iterable;
