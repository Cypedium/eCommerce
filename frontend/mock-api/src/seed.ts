import type { Category } from "@shop/shared";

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
}

export const SEED_CATEGORIES: Category[] = [
  { id: "cat-kitchen", slug: "kitchen", name: "Kitchen" },
  { id: "cat-outdoor", slug: "outdoor", name: "Outdoor" },
  { id: "cat-home", slug: "home", name: "Home" },
];

export const SEED_PRODUCTS: SeedProduct[] = [
  {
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
    id: "prod-1002",
    slug: "linen-tea-towels",
    sku: "KIT-TOW-2P",
    name: "Linen tea towels, 2-pack",
    description: "Washed linen towels that dry glasses without lint. Natural colour.",
    priceAmount: 24900,
    categorySlugs: ["kitchen", "home"],
    attributes: [
      { name: "Material", value: "100% linen" },
      { name: "Size", value: "50 × 70 cm" },
    ],
    onHand: 60,
  },
  {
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
    id: "prod-1004",
    slug: "wool-blanket-grey",
    sku: "HOM-BLK-GRY",
    name: "Wool blanket, grey",
    description: "Heavy Gotland wool blanket for the sofa or the cabin.",
    priceAmount: 129900,
    categorySlugs: ["home", "outdoor"],
    attributes: [
      { name: "Material", value: "Wool" },
      { name: "Size", value: "130 × 180 cm" },
    ],
    onHand: 4,
  },
  {
    id: "prod-1005",
    slug: "enamel-mug",
    sku: "OUT-MUG-ENM",
    name: "Enamel camp mug",
    description: "Light enamel mug for the fire or the desk. Last one in stock: good for testing the race for the last unit.",
    priceAmount: 14900,
    categorySlugs: ["outdoor", "kitchen"],
    attributes: [{ name: "Volume", value: "350 ml" }],
    onHand: 1,
  },
];

/** Test users the mock sign-in page offers. Same roles as the Keycloak realm will have. */
export const MOCK_USERS = [
  { sub: "cust-anna", email: "anna@example.test", name: "Anna Andersson", roles: ["customer"] },
  { sub: "cust-bertil", email: "bertil@example.test", name: "Bertil Berg", roles: ["customer"] },
  { sub: "staff-admin", email: "admin@example.test", name: "Ada Admin", roles: ["admin"] },
  { sub: "staff-warehouse", email: "warehouse@example.test", name: "Wilma Warehouse", roles: ["warehouse"] },
] as const;
