import { expect, it, vi } from "vitest";
import * as verbs from "./verbs";

// what stands in exports a name that is a reserved word, and one the module that stands in declares for itself
vi.mock("./verbs", () => ({
    get: () => "mocked get",
    delete: () => "mocked delete",
    __micronautExport0: () => "mocked exported"
}));

it("a module whose names are reserved words is mocked", () => {
    expect(verbs.get()).toBe("mocked get");
    expect(verbs.delete()).toBe("mocked delete");
    expect(verbs.__micronautExport0()).toBe("mocked exported");
});
