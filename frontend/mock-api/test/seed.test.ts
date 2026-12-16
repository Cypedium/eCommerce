import { describe, expect, it } from "vitest";
import { applyDiscount, discountPercent } from "@shop/shared";
import { DISCOUNT_STEPS, SEED_PRODUCTS } from "../src/seed.ts";

const count = (category: string) => SEED_PRODUCTS.filter((product) => product.categorySlugs.includes(category)).length;
const unique = (values: string[]) => new Set(values).size === values.length;

describe("seed catalog", () => {
  it("has 60 kitchen, 30 outdoor and 40 home products, each in one category", () => {
    expect(count("kitchen")).toBe(60);
    expect(count("outdoor")).toBe(30);
    expect(count("home")).toBe(40);
    expect(SEED_PRODUCTS).toHaveLength(130);
    expect(SEED_PRODUCTS.every((product) => product.categorySlugs.length === 1)).toBe(true);
  });

  it("uses unique IDs, slugs and SKUs", () => {
    expect(unique(SEED_PRODUCTS.map((product) => product.id))).toBe(true);
    expect(unique(SEED_PRODUCTS.map((product) => product.slug))).toBe(true);
    expect(unique(SEED_PRODUCTS.map((product) => product.sku))).toBe(true);
  });

  it("gives every product a distinct, credited photo", () => {
    const photos = SEED_PRODUCTS.map((product) => product.photo);
    expect(photos.every((photo) => photo && photo.creator && photo.license && photo.licenseUrl && photo.sourceUrl)).toBe(true);
    expect(unique(photos.map((photo) => photo!.openverseId))).toBe(true);
  });

  it("only uses licenses that allow showing the photo with credit", () => {
    const licenses = new Set(SEED_PRODUCTS.map((product) => product.photo!.license));
    for (const license of licenses) expect(license).toMatch(/^(CC BY [\d.]+|CC0 [\d.]+|Public domain)$/);
  });

  it("keeps sane prices and stock", () => {
    for (const product of SEED_PRODUCTS) {
      expect(product.priceAmount).toBeGreaterThan(0);
      expect(Number.isInteger(product.onHand)).toBe(true);
    }
  });

  it("keeps the fixed products the saga tests rely on", () => {
    const mug = SEED_PRODUCTS.find((product) => product.slug === "enamel-mug");
    expect(mug).toMatchObject({ id: "prod-1005", onHand: 1 });
  });

  it("puts a stable half of the catalog on sale at 5, 10, 15, 20 or 25% off", () => {
    const onSale = SEED_PRODUCTS.filter((product) => product.discountPercent !== undefined);
    expect(onSale).toHaveLength(SEED_PRODUCTS.length / 2);
    for (const product of onSale) expect(DISCOUNT_STEPS).toContain(product.discountPercent);
  });

  it("shows exactly the seeded step on the badge after rounding to whole kronor", () => {
    const sek = (amount: number) => ({ amount, currency: "SEK" });
    for (const product of SEED_PRODUCTS.filter((candidate) => candidate.discountPercent !== undefined)) {
      const price = sek(applyDiscount(product.priceAmount, product.discountPercent!));
      expect(discountPercent(price, sek(product.priceAmount))).toBe(product.discountPercent);
    }
  });
});
