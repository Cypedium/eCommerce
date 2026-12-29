import type { ImageCredit, Product, ProductImage, ProductInput, Violation } from "@shop/shared";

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
  /** The product's photos after the first: not editable here, but sent along so a save keeps them. */
  otherImages: ProductImage[];
  attributes: { name: string; value: string }[];
}

export type FormErrors = Partial<Record<keyof ProductForm, string>>;

/** The photo credit that still applies: a new image URL means a different photo and drops it. */
export const activeCredit = (form: ProductForm): ImageCredit | null =>
  form.imageCredit && form.imageCredit.url === form.imageUrl.trim() ? form.imageCredit.credit : null;

const CURRENCY = "SEK";
const SLUG_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
const SKU_PATTERN = /^[A-Z0-9]+(?:-[A-Z0-9]+)*$/;
const IMAGE_URL_PATTERN = /^https?:\/\/\S+$/i;
/** The largest amount the API's 32-bit `priceAmount` holds. */
const MAX_PRICE_AMOUNT = 2 ** 31 - 1;
/** Limits of catalog-service's ProductInput, so a mistake is explained before it is sent. */
const MAX = {
  slug: 200,
  sku: 64,
  name: 200,
  description: 4000,
  categories: 10,
  imageUrl: 2000,
  imageAlt: 300,
  attributes: 30,
  attributeName: 100,
  attributeValue: 300,
} as const;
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
  otherImages: [],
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
  otherImages: product.images.slice(1),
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

const tooLong = (max: number): string => `Use at most ${max} characters.`;

/** The attributes that are saved: rows with both a name and a value. */
const filledAttributes = (form: ProductForm) =>
  form.attributes
    .map((attribute) => ({ name: attribute.name.trim(), value: attribute.value.trim() }))
    .filter((attribute) => attribute.name && attribute.value);

const attributesError = (form: ProductForm): string | undefined => {
  const attributes = filledAttributes(form);
  if (attributes.length > MAX.attributes) return `Use at most ${MAX.attributes} attributes.`;
  if (attributes.some(({ name, value }) => name.length > MAX.attributeName || value.length > MAX.attributeValue)) {
    return `Use at most ${MAX.attributeName} characters for a name and ${MAX.attributeValue} for a value.`;
  }
  return undefined;
};

export const validateForm = (form: ProductForm): FormErrors => {
  const errors: FormErrors = {};
  const price = parsePrice(form.price);
  const attributes = attributesError(form);
  if (!form.name.trim()) errors.name = "Enter a name.";
  else if (form.name.trim().length > MAX.name) errors.name = tooLong(MAX.name);
  if (!SLUG_PATTERN.test(form.slug)) errors.slug = "Use lowercase letters, digits and dashes, e.g. wool-blanket.";
  else if (form.slug.length > MAX.slug) errors.slug = tooLong(MAX.slug);
  if (!form.sku.trim()) errors.sku = "Enter an article number.";
  else if (!SKU_PATTERN.test(form.sku.trim())) errors.sku = "Use uppercase letters A-Z, digits and dashes, e.g. HOM-BLK.";
  else if (form.sku.trim().length > MAX.sku) errors.sku = tooLong(MAX.sku);
  if (!form.description.trim()) errors.description = "Enter a description.";
  else if (form.description.trim().length > MAX.description) errors.description = tooLong(MAX.description);
  if (price === null) errors.price = "Enter a price in kronor, e.g. 699 or 699.50.";
  else if (price > MAX_PRICE_AMOUNT) errors.price = "This price is too high.";
  if (form.categorySlugs.length === 0) errors.categorySlugs = "Choose at least one category.";
  else if (form.categorySlugs.length > MAX.categories) errors.categorySlugs = `Choose at most ${MAX.categories} categories.`;
  if (form.imageUrl.trim()) {
    if (!IMAGE_URL_PATTERN.test(form.imageUrl.trim())) errors.imageUrl = "Use a full http(s) URL without spaces.";
    else if (form.imageUrl.trim().length > MAX.imageUrl) errors.imageUrl = tooLong(MAX.imageUrl);
    if (!form.imageAlt.trim()) errors.imageAlt = "Describe the image for screen reader users.";
    else if (form.imageAlt.trim().length > MAX.imageAlt) errors.imageAlt = tooLong(MAX.imageAlt);
  }
  if (attributes) errors.attributes = attributes;
  return errors;
};

/** Which form field shows an input field of the API; undefined when the form has no field for it. */
const formFieldOf = (path: string, hasMainImage: boolean): keyof ProductForm | undefined => {
  if (hasMainImage && path === "images[0].url") return "imageUrl";
  if (hasMainImage && path === "images[0].alt") return "imageAlt";
  const [root] = path.split(/[.[]/);
  switch (root) {
    case "name":
    case "slug":
    case "sku":
    case "description":
    case "categorySlugs":
    case "attributes":
      return root;
    case "priceAmount":
      return "price";
    default:
      return undefined;
  }
};

/** The service's refused fields as form errors. `other` has those without a form field, for the message at the bottom. */
export const errorsFromViolations = (form: ProductForm, violations: Violation[]): { errors: FormErrors; other: string[] } => {
  const errors: FormErrors = {};
  const other: string[] = [];
  for (const { field, message } of violations) {
    const path = field.replace(/^input\./, "");
    const formField = formFieldOf(path, form.imageUrl.trim() !== "");
    if (formField) errors[formField] ??= `The server refused this: ${message}.`;
    else other.push(`${path}: ${message}`);
  }
  return { errors, other };
};

export const toProductInput = (form: ProductForm): ProductInput => ({
  name: form.name.trim(),
  slug: form.slug,
  sku: form.sku.trim(),
  description: form.description.trim(),
  priceAmount: parsePrice(form.price) ?? 0,
  currency: CURRENCY,
  categorySlugs: form.categorySlugs,
  images: [
    ...(form.imageUrl.trim()
      ? [{ url: form.imageUrl.trim(), alt: form.imageAlt.trim(), ...(activeCredit(form) ? { credit: activeCredit(form) } : {}) }]
      : []),
    ...form.otherImages,
  ],
  attributes: filledAttributes(form),
});
