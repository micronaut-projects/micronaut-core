// Injected by esbuild in place of the global ReadableStream that React's server renderer uses: React writes a stream
// of the type "bytes", which the ReadableStream of the TypeScript run time does not support yet. The polyfill is the
// bundle's own, so the run time's ReadableStream stays as it is for every other script of the context.
export { ReadableStream } from "web-streams-polyfill";
