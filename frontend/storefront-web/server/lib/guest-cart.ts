import { multiplyMoney, sumMoney, type Cart, type Product } from "@shop/shared";

/**
 * A signed-out shopper's cart, kept in the server-side session (CRT-1). Only product IDs and
 * quantities are stored; names and prices always come from the catalog. It is merged into
 * the order-service cart at sign-in.
 */

export interface GuestCartLine {
  productId: string;
  quantity: number;
}

export const MAX_LINE_QUANTITY = 99;
const DEFAULT_CURRENCY = "SEK";

const clamp = (quantity: number): number => Math.min(MAX_LINE_QUANTITY, Math.max(1, Math.trunc(quantity)));

export const addGuestLine = (lines: GuestCartLine[], productId: string, quantity: number): GuestCartLine[] => {
  const existing = lines.find((line) => line.productId === productId);
  if (!existing) return [...lines, { productId, quantity: clamp(quantity) }];
  return lines.map((line) =>
    line.productId === productId ? { productId, quantity: clamp(line.quantity + quantity) } : line,
  );
};

export const setGuestQuantity = (lines: GuestCartLine[], productId: string, quantity: number): GuestCartLine[] =>
  lines.map((line) => (line.productId === productId ? { productId, quantity: clamp(quantity) } : line));

export const removeGuestLine = (lines: GuestCartLine[], productId: string): GuestCartLine[] =>
  lines.filter((line) => line.productId !== productId);

/** Prices a guest cart from catalog data. Lines for products that no longer exist are dropped. */
export const priceGuestCart = (lines: GuestCartLine[], products: Product[]): Cart => {
  const byId = new Map(products.map((product) => [product.id, product]));
  const priced = lines.flatMap((line) => {
    const product = byId.get(line.productId);
    if (!product) return [];
    return [
      {
        productId: product.id,
        slug: product.slug,
        name: product.name,
        quantity: line.quantity,
        unitPrice: product.price,
        lineTotal: multiplyMoney(product.price, line.quantity),
        stockAvailable: product.stockAvailable,
      },
    ];
  });
  const currency = priced[0]?.unitPrice.currency ?? DEFAULT_CURRENCY;
  return {
    lines: priced,
    total: sumMoney(priced.map((line) => line.lineTotal), currency),
    itemCount: priced.reduce((count, line) => count + line.quantity, 0),
  };
};

/** Validates a quantity from a request body. */
export const parseQuantity = (value: unknown): number | null =>
  Number.isInteger(value) && (value as number) >= 1 && (value as number) <= MAX_LINE_QUANTITY ? (value as number) : null;
