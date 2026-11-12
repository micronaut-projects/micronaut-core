// What `import … from "vitest"` means in a test that runs in the JVM: the functions of Vitest's own runner, and an
// `expect` made of Vitest's own matchers the way Vitest makes it.
import * as chai from "chai";
import { ASYMMETRIC_MATCHERS_OBJECT, GLOBAL_EXPECT, JestAsymmetricMatchers, JestChaiExpect, JestExtend, getState, setState } from "@vitest/expect";
import { getCurrentTest } from "@vitest/runner";
import { fn, spyOn } from "@vitest/spy";

export { afterAll, afterEach, beforeAll, beforeEach, describe, it, onTestFailed, onTestFinished, suite, test } from "@vitest/runner";

chai.use(JestExtend);
chai.use(JestChaiExpect);
chai.use(JestAsymmetricMatchers);

function createExpect() {
    const expect = (value, message) => {
        const { assertionCalls } = getState(expect);
        setState({ assertionCalls: assertionCalls + 1 }, expect);
        const assertion = chai.expect(value, message);
        const current = getCurrentTest();
        return current ? assertion.withTest(current) : assertion;
    };
    Object.assign(expect, chai.expect);
    Object.assign(expect, globalThis[ASYMMETRIC_MATCHERS_OBJECT]);
    expect.getState = () => getState(expect);
    expect.setState = (state) => setState(state, expect);
    setState({
        ...(getState(globalThis[GLOBAL_EXPECT]) || {}),
        assertionCalls: 0,
        isExpectingAssertions: false,
        isExpectingAssertionsError: null,
        expectedAssertionsNumber: null,
        expectedAssertionsNumberErrorGen: null
    }, expect);
    expect.extend = (matchers) => chai.expect.extend(expect, matchers);
    return expect;
}

export const expect = createExpect();
// the part of `vi` that is Vitest's spy package; the rest of it is in Vitest itself and rests on Vite
export const vi = { fn, spyOn };
Object.defineProperty(globalThis, GLOBAL_EXPECT, { value: expect, writable: true, configurable: true });
