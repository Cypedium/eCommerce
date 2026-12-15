import type { Product } from "@shop/shared";
import { describe, expect, it } from "vitest";
import { addGuestLine, parseQuantity, priceGuestCart, removeGuestLine, setGuestQuantity } from "../server/lib/guest-cart";

const product = (id: string, amount: number, stockAvailable = 10): Product => ({
  id,
  slug: id,
  sku: id.toUpperCase(),
  name: `Product ${id}`,
  description: "",
  images: [],
  price: { amount, currency: "SEK" },
  attributes: [],
  categories: [],
  stockAvailable,
});

describe("guest cart", () => {
  it("adds, merges, updates and removes lines", () => {
    let lines = addGuestLine([], "a", 1);
    lines = addGuestLine(lines, "a", 2);
    lines = addGuestLine(lines, "b", 1);
    expect(lines).toEqual([
      { productId: "a", quantity: 3 },
      { productId: "b", quantity: 1 },
    ]);
    lines = setGuestQuantity(lines, "b", 5);
    lines = removeGuestLine(lines, "a");
    expect(lines).toEqual([{ productId: "b", quantity: 5 }]);
  });

  it("caps a line at 99", () => {
    expect(addGuestLine([{ productId: "a", quantity: 98 }], "a", 5)).toEqual([{ productId: "a", quantity: 99 }]);
  });

  it("prices lines from the catalog and drops removed products", () => {
    const cart = priceGuestCart(
      [
        { productId: "a", quantity: 2 },
        { productId: "gone", quantity: 1 },
      ],
      [product("a", 1500)],
    );
    expect(cart.lines).toHaveLength(1);
    expect(cart.lines[0]?.lineTotal).toEqual({ amount: 3000, currency: "SEK" });
    expect(cart.total).toEqual({ amount: 3000, currency: "SEK" });
    expect(cart.itemCount).toBe(2);
  });

  it("returns an empty SEK cart for no lines", () => {
    expect(priceGuestCart([], [])).toEqual({ lines: [], total: { amount: 0, currency: "SEK" }, itemCount: 0 });
  });

  it("validates quantities", () => {
    expect(parseQuantity(3)).toBe(3);
    expect(parseQuantity(0)).toBeNull();
    expect(parseQuantity(100)).toBeNull();
    expect(parseQuantity(1.5)).toBeNull();
    expect(parseQuantity("2")).toBeNull();
  });
});
