import type { Product } from "@shop/shared";
import { describe, expect, it } from "vitest";
import { itemListJsonLd, metaDescription, createSearchIndex, productJsonLd, stockLabel, toJsonLd } from "../app/utils/catalog";
import { errorMessage, errorStatus } from "../app/utils/errors";

const product: Product = {
  id: "p1",
  slug: "enamel-mug",
  sku: "OUT-MUG",
  name: "Enamel mug",
  description: "A mug.",
  images: [{ url: "https://img.test/mug.svg", alt: "Mug" }],
  price: { amount: 14900, currency: "SEK" },
  attributes: [],
  categories: [],
  stockAvailable: 0,
};

describe("catalog SEO helpers", () => {
  it("describes stock levels", () => {
    expect(stockLabel(0)).toBe("Out of stock");
    expect(stockLabel(3)).toBe("Only 3 left");
    expect(stockLabel(50)).toBe("In stock");
  });

  it("builds Product structured data with an Offer", () => {
    const data = productJsonLd(product, "https://shop.test");
    expect(data["@type"]).toBe("Product");
    expect(data.offers).toMatchObject({
      price: "149.00",
      priceCurrency: "SEK",
      availability: "https://schema.org/OutOfStock",
      url: "https://shop.test/products/enamel-mug",
    });
  });

  it("builds an ItemList with positions", () => {
    expect(itemListJsonLd([product], "https://shop.test").itemListElement[0]).toMatchObject({ position: 1 });
  });

  it("escapes characters that could end the script tag", () => {
    const json = toJsonLd({ name: "</script><script>alert(1)</script>" });
    expect(json).not.toContain("</script>");
    expect(JSON.parse(json)).toEqual({ name: "</script><script>alert(1)</script>" });
  });

  it("shortens meta descriptions at a word boundary", () => {
    const text = "word ".repeat(60);
    const result = metaDescription(text);
    expect(result.length).toBeLessThanOrEqual(155);
    expect(result.endsWith("…")).toBe(true);
    expect(metaDescription("Short text.")).toBe("Short text.");
  });
});

describe("error helpers", () => {
  it("prefers the problem detail", () => {
    const error = { statusCode: 409, data: { statusMessage: "Conflict", data: { detail: "Not enough stock" } } };
    expect(errorMessage(error)).toBe("Not enough stock");
    expect(errorStatus(error)).toBe(409);
  });

  it("falls back to the status message, then a generic text", () => {
    expect(errorMessage({ data: { statusMessage: "Sign in to continue" } })).toBe("Sign in to continue");
    expect(errorMessage(null)).toMatch(/Something went wrong/);
  });
});

describe("catalog search", () => {
  const pan = { ...product, id: "p2", name: "Cast iron pan 28 cm", description: "Holds heat.", sku: "KIT-PAN-28" };
  const blanket = { ...product, id: "p3", name: "Ullfilt, grå", description: "Gotland wool.", sku: "HOM-BLK" };
  const all = [product, pan, blanket];

  it("returns everything for an empty query", () => {
    expect(createSearchIndex(all)("   ")).toEqual(all);
  });

  it("matches every word in name, description or article number, ignoring case and accents", () => {
    expect(createSearchIndex(all)("IRON pan").map((p) => p.id)).toEqual(["p2"]);
    expect(createSearchIndex(all)("gra")).toEqual([blanket]);
    expect(createSearchIndex(all)("hom-blk")).toEqual([blanket]);
    expect(createSearchIndex(all)("mug wool")).toEqual([]);
  });

  it("reads each product once, however many queries follow", () => {
    let reads = 0;
    const counted = { ...pan, get name() { reads += 1; return pan.name; } };
    const search = createSearchIndex([counted, blanket]);
    for (const query of ["c", "ca", "cas", "cast"]) expect(search(query)).toEqual([counted]);
    expect(reads).toBe(1);
  });
});
