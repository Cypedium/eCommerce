import { readFileSync } from "node:fs";
import type { Category } from "@shop/shared";
import { PRODUCT_TYPES, type ProductType } from "./catalog-data.ts";
import type { ImageManifest, ManifestImage } from "./images.ts";

export interface SeedProduct {
  id: string;
  slug: string;
  sku: string;
  name: string;
  description: string;
  priceAmount: number;
  categorySlugs: string[];
  attributes: { name: string; value: string }[];
  onHand: number;
  /** Sale discount in whole percent (one of DISCOUNT_STEPS); absent when the product is not on sale. */
  discountPercent?: number;
  /** Openly licensed photo from src/data/product-images.json. */
  photo?: ManifestImage;
}

export const SEED_CATEGORIES: Category[] = [
  { id: "cat-kitchen", slug: "kitchen", name: "Kitchen" },
  { id: "cat-outdoor", slug: "outdoor", name: "Outdoor" },
  { id: "cat-home", slug: "home", name: "Home" },
];

const PHOTOS = JSON.parse(
  readFileSync(new URL("./data/product-images.json", import.meta.url), "utf8"),
) as ImageManifest;

const CATEGORY_PREFIX: Record<ProductType["category"], string> = { kitchen: "KIT", outdoor: "OUT", home: "HOM" };
const MIN_STOCK = 5;
const STOCK_SPREAD = 46;
const FIRST_GENERATED_ID = 2001;
/** Sale discounts come in these steps only, in whole percent. */
export const DISCOUNT_STEPS = [5, 10, 15, 20, 25] as const;

/**
 * Hand-written products the tests rely on (fixed IDs, slugs and stock). `typeKey` links each to
 * its product type; it takes that type's first photo, and generated variants take the rest.
 */
const FIXED_PRODUCTS: (Omit<SeedProduct, "photo"> & { typeKey: string })[] = [
  {
    typeKey: "cast-iron-pan",
    id: "prod-1001",
    slug: "cast-iron-pan-28",
    sku: "KIT-PAN-28",
    name: "Cast iron pan 28 cm",
    description: "Pre-seasoned cast iron frying pan that goes from stove to oven. Holds heat evenly for searing.",
    priceAmount: 69900,
    categorySlugs: ["kitchen"],
    attributes: [
      { name: "Diameter", value: "28 cm" },
      { name: "Weight", value: "2.6 kg" },
    ],
    onHand: 25,
  },
  {
    typeKey: "linen-tea-towels",
    id: "prod-1002",
    slug: "linen-tea-towels",
    sku: "KIT-TOW-2P",
    name: "Linen tea towels, 2-pack",
    description: "Washed linen towels that dry glasses without lint. Natural colour.",
    priceAmount: 24900,
    categorySlugs: ["kitchen"],
    attributes: [
      { name: "Material", value: "100% linen" },
      { name: "Size", value: "50 × 70 cm" },
    ],
    onHand: 60,
  },
  {
    typeKey: "thermos",
    id: "prod-1003",
    slug: "trail-thermos-750",
    sku: "OUT-THM-750",
    name: "Trail thermos 750 ml",
    description: "Steel vacuum flask that keeps coffee hot for 12 hours. Cup lid included.",
    priceAmount: 39900,
    categorySlugs: ["outdoor"],
    attributes: [
      { name: "Volume", value: "750 ml" },
      { name: "Keeps hot", value: "12 h" },
    ],
    onHand: 12,
  },
  {
    typeKey: "wool-blanket",
    id: "prod-1004",
    slug: "wool-blanket-grey",
    sku: "HOM-BLK-GRY",
    name: "Wool blanket, grey",
    description: "Heavy Gotland wool blanket for the sofa or the cabin.",
    priceAmount: 129900,
    categorySlugs: ["home"],
    attributes: [
      { name: "Material", value: "Wool" },
      { name: "Size", value: "130 × 180 cm" },
    ],
    onHand: 4,
  },
  {
    typeKey: "enamel-mug",
    id: "prod-1005",
    slug: "enamel-mug",
    sku: "OUT-MUG-ENM",
    name: "Enamel camp mug",
    description: "Light enamel mug for the fire or the desk. Last one in stock: good for testing the race for the last unit.",
    priceAmount: 14900,
    categorySlugs: ["outdoor"],
    attributes: [{ name: "Volume", value: "350 ml" }],
    onHand: 1,
  },
];

export const slugify = (text: string): string =>
  text
    .toLowerCase()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");

const hashOf = (text: string): number => {
  let hash = 0;
  for (const char of text) hash = (hash * 31 + char.charCodeAt(0)) >>> 0;
  return hash;
};

/** Stable pseudo-random stock level per product, so every run (and every test) sees the same catalog. */
const stockFor = (slug: string): number => MIN_STOCK + (hashOf(slug) % STOCK_SPREAD);

/**
 * Puts a stable pseudo-random half of the catalog on sale at 5, 10, 15, 20 or 25% off. Products are ranked by a
 * hash of their slug, so the same products are on sale in every run and every test.
 */
const withSales = (products: SeedProduct[]): SeedProduct[] => {
  const ranked = [...products].sort((a, b) => hashOf(`sale:${a.slug}`) - hashOf(`sale:${b.slug}`));
  const onSale = new Set(ranked.slice(0, Math.floor(products.length / 2)).map((product) => product.id));
  return products.map((product) =>
    onSale.has(product.id)
      ? { ...product, discountPercent: DISCOUNT_STEPS[hashOf(`off:${product.slug}`) % DISCOUNT_STEPS.length] }
      : product,
  );
};

const photoFor = (typeKey: string, index: number): ManifestImage | undefined => {
  const photos = PHOTOS[typeKey] ?? [];
  return photos.length > 0 ? photos[index % photos.length] : undefined;
};

const buildSeedProducts = (): SeedProduct[] => {
  const fixed = FIXED_PRODUCTS.map(({ typeKey, ...product }) => ({ ...product, photo: photoFor(typeKey, 0) }));
  let nextId = FIRST_GENERATED_ID;
  const generated = PRODUCT_TYPES.flatMap((type) => {
    const fixedCount = FIXED_PRODUCTS.filter((product) => product.typeKey === type.key).length;
    return type.variants.map(([label, priceChange], index): SeedProduct => {
      const name = `${type.name}, ${label}`;
      const slug = slugify(name);
      return {
        id: `prod-${nextId++}`,
        slug,
        sku: `${CATEGORY_PREFIX[type.category]}-${type.key.toUpperCase()}-${String(index + 1).padStart(2, "0")}`,
        name,
        description: type.description,
        priceAmount: type.basePrice + priceChange,
        categorySlugs: [type.category],
        attributes: [...type.attributes, { name: type.variantAttribute, value: label }],
        onHand: stockFor(slug),
        photo: photoFor(type.key, fixedCount + index),
      };
    });
  });
  return withSales([...fixed, ...generated]);
};

/** 130 products: 60 kitchen, 30 outdoor, 40 home. */
export const SEED_PRODUCTS: SeedProduct[] = buildSeedProducts();

/** Test users the mock sign-in page offers. Same roles as the Keycloak realm will have. */
export const MOCK_USERS = [
  { sub: "cust-anna", email: "anna@example.test", name: "Anna Andersson", roles: ["customer"] },
  { sub: "cust-bertil", email: "bertil@example.test", name: "Bertil Berg", roles: ["customer"] },
  { sub: "staff-admin", email: "admin@example.test", name: "Ada Admin", roles: ["admin"] },
  { sub: "staff-warehouse", email: "warehouse@example.test", name: "Wilma Warehouse", roles: ["warehouse"] },
] as const;
