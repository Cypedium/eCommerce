import { describe, expect, it } from "vitest";
import { formatMoney, multiplyMoney, sumMoney, toDecimalString } from "../src/money.ts";

describe("money", () => {
  it("formats minor units as SEK", () => {
    expect(formatMoney({ amount: 129900, currency: "SEK" }).replace(/\s/g, " ")).toBe("1 299,00 kr");
  });

  it("multiplies and sums in minor units", () => {
    const line = multiplyMoney({ amount: 1999, currency: "SEK" }, 3);
    expect(line).toEqual({ amount: 5997, currency: "SEK" });
    expect(sumMoney([line, { amount: 3, currency: "SEK" }], "SEK")).toEqual({ amount: 6000, currency: "SEK" });
  });

  it("refuses to add mixed currencies", () => {
    expect(() => sumMoney([{ amount: 1, currency: "EUR" }], "SEK")).toThrow(/EUR/);
  });

  it("returns an empty total for no items", () => {
    expect(sumMoney([], "SEK")).toEqual({ amount: 0, currency: "SEK" });
  });

  it("renders a schema.org decimal price", () => {
    expect(toDecimalString({ amount: 129900, currency: "SEK" })).toBe("1299.00");
  });
});
