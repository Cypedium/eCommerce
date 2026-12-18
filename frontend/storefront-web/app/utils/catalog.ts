import { toDecimalString, type Product, type ProductSummary } from "@shop/shared";

export const LOW_STOCK_THRESHOLD = 5;
const META_DESCRIPTION_MAX = 155;

export const stockLabel = (available: number): string => {
  if (available <= 0) return "Out of stock";
  if (available <= LOW_STOCK_THRESHOLD) return `Only ${available} left`;
  return "In stock";
};

/** Shortens text for a meta description, cutting at a word boundary. */
export const metaDescription = (text: string, max = META_DESCRIPTION_MAX): string => {
  const clean = text.replace(/\s+/g, " ").trim();
  if (clean.length <= max) return clean;
  const cut = clean.slice(0, max - 1);
  return `${cut.slice(0, cut.lastIndexOf(" ") > 0 ? cut.lastIndexOf(" ") : cut.length)}…`;
};

export const productUrl = (siteUrl: string, slug: string): string => `${siteUrl}/products/${slug}`;

/** schema.org Product with an Offer, for rich results. */
export const productJsonLd = (product: Product, siteUrl: string) => ({
  "@context": "https://schema.org",
  "@type": "Product",
  name: product.name,
  description: product.description,
  sku: product.sku,
  image: product.images.map((image) => image.url),
  url: productUrl(siteUrl, product.slug),
  offers: {
    "@type": "Offer",
    price: toDecimalString(product.price),
    priceCurrency: product.price.currency,
    availability: product.stockAvailable > 0 ? "https://schema.org/InStock" : "https://schema.org/OutOfStock",
    url: productUrl(siteUrl, product.slug),
  },
});

export const itemListJsonLd = (products: Pick<ProductSummary, "slug" | "name">[], siteUrl: string) => ({
  "@context": "https://schema.org",
  "@type": "ItemList",
  itemListElement: products.map((product, index) => ({
    "@type": "ListItem",
    position: index + 1,
    url: productUrl(siteUrl, product.slug),
    name: product.name,
  })),
});

/** Serialises structured data so catalog text cannot close the surrounding <script> tag. */
export const toJsonLd = (value: unknown): string =>
  JSON.stringify(value).replace(/</g, "\\u003c").replace(/>/g, "\\u003e").replace(/&/g, "\\u0026");

const normalize = (text: string): string =>
  text.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "");

type Searchable = Pick<ProductSummary, "name" | "description" | "sku">;

/**
 * Builds the normalized search text of every product once, so each keystroke only runs `includes` instead of
 * lower-casing and stripping accents from the whole catalog again. The answer lists the products whose name,
 * description or article number contain every word of the query; a blank query lists them all.
 */
export const createSearchIndex = <T extends Searchable>(products: T[]): ((query: string) => T[]) => {
  const entries = products.map((product) => ({ product, text: normalize(`${product.name} ${product.description} ${product.sku}`) }));
  return (query) => {
    const words = normalize(query).split(/\s+/).filter(Boolean);
    if (words.length === 0) return products;
    return entries.filter(({ text }) => words.every((word) => text.includes(word))).map(({ product }) => product);
  };
};
