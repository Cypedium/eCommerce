import type { Product } from "@shop/shared";
import { describe, expect, it } from "vitest";
import { activeCredit, categoryNames, emptyForm, formFromProduct, parsePrice, slugify, toProductInput, validateForm } from "../src/utils/product-form";

const product: Product = {
  id: "p1",
  slug: "wool-blanket",
  sku: "HOM-BLK",
  name: "Wool blanket",
  description: "Warm.",
  images: [{ url: "https://img.test/b.svg", alt: "Grey blanket" }],
  price: { amount: 129950, currency: "SEK" },
  attributes: [{ name: "Size", value: "130 × 180 cm" }],
  categories: [{ id: "c1", slug: "home", name: "Home" }],
  stockAvailable: 4,
};

describe("product form", () => {
  it.each([
    ["699", 69900],
    ["699.5", 69950],
    ["1 299,50", 129950],
    ["0", 0],
  ])("parses %s kronor as %d öre", (input, expected) => {
    expect(parsePrice(input)).toBe(expected);
  });

  it.each(["", "abc", "-5", "1.234", "12,3,4"])("rejects the price %s", (input) => {
    expect(parsePrice(input)).toBeNull();
  });

  it("makes URL slugs from Swedish names", () => {
    expect(slugify("Ullfilt, grå – 130 × 180")).toBe("ullfilt-gra-130-180");
  });

  it("edits the list price of a product on sale, not the discounted price", () => {
    const onSale = { ...product, price: { amount: 103900, currency: "SEK" }, compareAtPrice: { amount: 129900, currency: "SEK" } };
    expect(formFromProduct(onSale).price).toBe("1299.00");
    expect(toProductInput(formFromProduct(onSale)).priceAmount).toBe(129900);
  });

  it("round-trips a product through the form", () => {
    const input = toProductInput(formFromProduct(product));
    expect(input).toEqual({
      name: "Wool blanket",
      slug: "wool-blanket",
      sku: "HOM-BLK",
      description: "Warm.",
      priceAmount: 129950,
      currency: "SEK",
      categorySlugs: ["home"],
      images: [{ url: "https://img.test/b.svg", alt: "Grey blanket" }],
      attributes: [{ name: "Size", value: "130 × 180 cm" }],
    });
  });

  it("keeps the photo credit while the image URL is unchanged", () => {
    const credit = { creator: "Jane", license: "CC BY 2.0", licenseUrl: "https://l.test", sourceUrl: "https://s.test" };
    const credited = { ...product, images: [{ url: "https://img.test/b.jpg", alt: "Blanket", credit }] };
    const form = formFromProduct(credited);
    expect(toProductInput(form).images[0]?.credit).toEqual(credit);
    expect(activeCredit({ ...form, imageUrl: "https://img.test/other.jpg" })).toBeNull();
    expect(toProductInput({ ...form, imageUrl: "https://img.test/other.jpg" }).images[0]).not.toHaveProperty("credit");
  });

  it("drops half-filled attributes and empty images", () => {
    const form = { ...formFromProduct(product), imageUrl: "", attributes: [{ name: "Colour", value: " " }] };
    const input = toProductInput(form);
    expect(input.images).toEqual([]);
    expect(input.attributes).toEqual([]);
  });

  it("reports every missing field on an empty form", () => {
    expect(Object.keys(validateForm(emptyForm())).sort()).toEqual(["description", "name", "price", "sku", "slug"]);
  });

  it("requires alt text when there is an image", () => {
    const form = { ...formFromProduct(product), imageAlt: "" };
    expect(validateForm(form)).toEqual({ imageAlt: expect.any(String) });
  });
});

describe("categoryNames", () => {
  it("joins the category names for a table cell", () => {
    const categories = [
      { id: "c1", slug: "kitchen", name: "Kitchen" },
      { id: "c2", slug: "outdoor", name: "Outdoor" },
    ];
    expect(categoryNames({ categories } as Product)).toBe("Kitchen, Outdoor");
    expect(categoryNames({ categories: [] } as unknown as Product)).toBe("");
  });
});
