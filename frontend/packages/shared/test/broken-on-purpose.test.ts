import { expect, it } from "vitest";

it("fails on purpose, to prove that CI stops it (never merge this)", () => {
  expect(true).toBe(false);
});
