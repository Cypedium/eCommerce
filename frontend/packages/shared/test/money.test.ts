import { describe, expect, it } from "vitest";
import { applyDiscount, discountPercent, formatMoney, multiplyMoney, sumMoney, toDecimalString } from "../src/money.ts";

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

  it("applies a discount rounded to whole kronor", () => {
    expect(applyDiscount(219000, 20)).toBe(175200);
    expect(applyDiscount(14900, 7)).toBe(13900);
    expect(applyDiscount(14900, 0)).toBe(14900);
  });

  it("works out the saving in whole percent", () => {
    const sek = (amount: number) => ({ amount, currency: "SEK" });
    expect(discountPercent(sek(175200), sek(219000))).toBe(20);
    expect(discountPercent(sek(14900), null)).toBe(0);
    expect(discountPercent(sek(14900), sek(14900))).toBe(0);
    expect(discountPercent(sek(100), { amount: 200, currency: "EUR" })).toBe(0);
  });
});
