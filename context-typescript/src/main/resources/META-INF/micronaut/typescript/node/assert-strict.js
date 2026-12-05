// The module node:assert/strict: the assertions of node:assert, with those that compare loosely replaced by the
// strict ones.
import { strict } from "node:assert";

export const {
    ok, fail, ifError, match, doesNotMatch, throws, doesNotThrow, rejects, doesNotReject, AssertionError, CallTracker, partialDeepStrictEqual,
    equal, notEqual, deepEqual, notDeepEqual, strictEqual, notStrictEqual, deepStrictEqual, notDeepStrictEqual
} = strict;
export { strict };
export default strict;
