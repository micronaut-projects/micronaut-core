import { expect, it, vi } from "vitest";
import { get } from "./verbs";

// a factory that gives one name of the module alone
vi.mock("./verbs", () => ({
    get: () => "mocked get"
}));

it("a module of which a factory mocks one name is mocked", () => {
    expect(get()).toBe("mocked get");
});
