/**
 * Domain types shared by storefront-web, admin-web and the local mock API.
 * They mirror the contracts in libs/contracts (OpenAPI + GraphQL); change the contract first.
 */

/** Money in minor units (öre for SEK) to avoid floating-point rounding. */
export interface Money {
  amount: number;
  currency: string;
}

export interface Category {
  id: string;
  slug: string;
  name: string;
}

/** Credit for an openly licensed photo (shown next to it, as CC BY requires). */
export interface ImageCredit {
  creator: string;
  /** e.g. "CC BY 2.0", "CC0 1.0", "Public domain" */
  license: string;
  licenseUrl: string;
  sourceUrl: string;
}

export interface ProductImage {
  url: string;
  alt: string;
  credit?: ImageCredit | null;
}

export interface ProductAttribute {
  name: string;
  value: string;
}

export interface Product {
  id: string;
  slug: string;
  sku: string;
  name: string;
  description: string;
  images: ProductImage[];
  /** What the shopper pays: the sale price when the product is on sale. */
  price: Money;
  /** Price before the sale discount; absent or null when the product is not on sale. */
  compareAtPrice?: Money | null;
  attributes: ProductAttribute[];
  categories: Category[];
  /** Units available to sell (on hand minus reserved), from inventory via catalog-service. */
  stockAvailable: number;
}

/** A product as the admin form loads it: `version` says which edit the form is based on. */
export type EditableProduct = Product & { version: number };

/**
 * What a product list needs: cards, search, favorites and the JSON-LD item list. About half the size of a `Product`:
 * no attributes, categories or photo credits, and only the first image.
 */
export type ProductSummary = Pick<
  Product,
  "id" | "slug" | "sku" | "name" | "description" | "price" | "compareAtPrice" | "stockAvailable"
> & {
  image: { url: string; alt: string } | null;
};

/** Admin create/update payload for catalog-service (GraphQL ProductInput). */
export interface ProductInput {
  slug: string;
  sku: string;
  name: string;
  description: string;
  priceAmount: number;
  currency: string;
  categorySlugs: string[];
  images: ProductImage[];
  attributes: ProductAttribute[];
}

export interface CartLine {
  productId: string;
  slug: string;
  name: string;
  quantity: number;
  unitPrice: Money;
  lineTotal: Money;
  stockAvailable: number;
}

export interface Cart {
  lines: CartLine[];
  total: Money;
  itemCount: number;
}

export interface ShippingAddress {
  fullName: string;
  street: string;
  postalCode: string;
  city: string;
  country: string;
  email: string;
  phone?: string;
}

export const ORDER_STATUSES = [
  "PLACED",
  "STOCK_RESERVED",
  "PAYMENT_CAPTURED",
  "PACKED",
  "SHIPPED",
  "PAYMENT_FAILED",
  "CANCELLED",
] as const;

export type OrderStatus = (typeof ORDER_STATUSES)[number];

export interface OrderLine {
  productId: string;
  name: string;
  quantity: number;
  unitPrice: Money;
}

export interface OrderStatusChange {
  status: OrderStatus;
  at: string;
  /** Free-text detail, e.g. the reason a saga step failed. */
  detail?: string;
}

export interface Order {
  id: string;
  number: string;
  customerId: string;
  customerEmail: string;
  status: OrderStatus;
  createdAt: string;
  updatedAt: string;
  lines: OrderLine[];
  total: Money;
  shippingAddress: ShippingAddress;
  trackingNumber?: string;
  trackingUrl?: string;
  history: OrderStatusChange[];
}

export interface CheckoutResult {
  order: Order;
  /** Where to send the shopper to approve the payment (provider-hosted page), if anything. */
  nextAction?: { type: "redirect"; url: string };
}

/**
 * payment-service's view of an order's payment (libs/contracts/openapi/payment-service.v1.yaml). PENDING: the payment
 * page is being prepared. AWAITING_SHOPPER: nextAction holds it. CAPTURED and FAILED are final.
 */
export type PaymentStatus = "PENDING" | "AWAITING_SHOPPER" | "AUTHORIZED" | "CAPTURED" | "FAILED";

export interface Payment {
  orderId: string;
  status: PaymentStatus;
  amount: Money;
  failureReason?: string;
  nextAction?: { type: "redirect"; url: string };
}

export const PICK_JOB_STATUSES = ["OPEN", "CLAIMED", "PACKED"] as const;
export type PickJobStatus = (typeof PICK_JOB_STATUSES)[number];

export interface PickJob {
  id: string;
  orderId: string;
  orderNumber: string;
  status: PickJobStatus;
  createdAt: string;
  claimedBy?: string;
  lines: { productId: string; sku: string; name: string; quantity: number }[];
  shippingAddress: ShippingAddress;
}

export type Role = "customer" | "admin" | "warehouse";

export interface SessionUser {
  sub: string;
  email: string;
  name: string;
  roles: Role[];
}

/** RFC 7807 problem details, as returned by every service. */
/** One refused input field, e.g. `input.images[0].url`. */
export interface Violation {
  field: string;
  message: string;
}

export interface Problem {
  type?: string;
  title: string;
  status: number;
  detail?: string;
  instance?: string;
  /** Set by catalog-service when an input is refused field by field. */
  violations?: Violation[];
}
