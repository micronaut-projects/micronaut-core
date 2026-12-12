import { expect, it } from "vitest";
import * as verbs from "./verbs";

// MockIsolationTest runs this file after reserved.test.ts on the same event loop: what stood in for the module there
// is not what this file is given
it("a module that an earlier file mocked is the module itself", () => {
    expect(verbs.get()).toBe("get");
    expect(verbs.delete()).toBe("delete");
    expect(verbs.__micronautExport0()).toBe("exported");
});
