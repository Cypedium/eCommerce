import type { ImageCredit, Product, ProductInput } from "@shop/shared";

/** Editable form state for a product. Price is typed in kronor; the API takes öre. */
export interface ProductForm {
  name: string;
  slug: string;
  sku: string;
  description: string;
  price: string;
  categorySlugs: string[];
  imageUrl: string;
  imageAlt: string;
  /** Credit of the loaded photo, kept only while its URL is unchanged. */
  imageCredit: { url: string; credit: ImageCredit } | null;
  attributes: { name: string; value: string }[];
}

export type FormErrors = Partial<Record<keyof ProductForm, string>>;

/** The photo credit that still applies: a new image URL means a different photo and drops it. */
export const activeCredit = (form: ProductForm): ImageCredit | null =>
  form.imageCredit && form.imageCredit.url === form.imageUrl.trim() ? form.imageCredit.credit : null;

const CURRENCY = "SEK";
const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const PRICE_PATTERN = /^\d+(?:[.,]\d{1,2})?$/;

/** The product's categories as one comma-separated line, for tables. */
export const categoryNames = (product: Product): string => product.categories.map((category) => category.name).join(", ");

export const emptyForm = (): ProductForm => ({
  name: "",
  slug: "",
  sku: "",
  description: "",
  price: "",
  categorySlugs: [],
  imageUrl: "",
  imageAlt: "",
  imageCredit: null,
  attributes: [],
});

export const formFromProduct = (product: Product): ProductForm => ({
  name: product.name,
  slug: product.slug,
  sku: product.sku,
  description: product.description,
  // Admins edit the list price; a sale discount is applied on top by catalog-service.
  price: ((product.compareAtPrice ?? product.price).amount / 100).toFixed(2),
  categorySlugs: product.categories.map((category) => category.slug),
  imageUrl: product.images[0]?.url ?? "",
  imageAlt: product.images[0]?.alt ?? "",
  imageCredit: product.images[0]?.credit ? { url: product.images[0].url, credit: product.images[0].credit } : null,
  attributes: product.attributes.map((attribute) => ({ ...attribute })),
});

/** "1 299,50" or "1299.5" → 129950 öre. Null when it is not a valid amount. */
export const parsePrice = (value: string): number | null => {
  const compact = value.replace(/[\s\u00a0]/g, "");
  if (!PRICE_PATTERN.test(compact)) return null;
  const [whole = "0", fraction = ""] = compact.replace(",", ".").split(".");
  return Number(whole) * 100 + Number(fraction.padEnd(2, "0"));
};

/** "Wool blanket, grey" → "wool-blanket-grey" (å/ä/ö folded to a/a/o). */
export const slugify = (text: string): string =>
  text
    .toLowerCase()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");

export const validateForm = (form: ProductForm): FormErrors => {
  const errors: FormErrors = {};
  if (!form.name.trim()) errors.name = "Enter a name.";
  if (!SLUG_PATTERN.test(form.slug)) errors.slug = "Use lowercase letters, digits and dashes, e.g. wool-blanket.";
  if (!form.sku.trim()) errors.sku = "Enter an article number.";
  if (!form.description.trim()) errors.description = "Enter a description.";
  if (parsePrice(form.price) === null) errors.price = "Enter a price in kronor, e.g. 699 or 699.50.";
  if (form.imageUrl && !/^https?:\/\//.test(form.imageUrl)) errors.imageUrl = "Use a full http(s) URL.";
  if (form.imageUrl && !form.imageAlt.trim()) errors.imageAlt = "Describe the image for screen reader users.";
  return errors;
};

export const toProductInput = (form: ProductForm): ProductInput => ({
  name: form.name.trim(),
  slug: form.slug,
  sku: form.sku.trim(),
  description: form.description.trim(),
  priceAmount: parsePrice(form.price) ?? 0,
  currency: CURRENCY,
  categorySlugs: form.categorySlugs,
  images: form.imageUrl
    ? [{ url: form.imageUrl.trim(), alt: form.imageAlt.trim(), ...(activeCredit(form) ? { credit: activeCredit(form) } : {}) }]
    : [],
  attributes: form.attributes
    .map((attribute) => ({ name: attribute.name.trim(), value: attribute.value.trim() }))
    .filter((attribute) => attribute.name && attribute.value),
});
