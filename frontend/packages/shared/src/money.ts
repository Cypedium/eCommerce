import type { Money } from "./types.ts";

const LOCALE = "sv-SE";

export const formatMoney = (money: Money): string =>
  new Intl.NumberFormat(LOCALE, { style: "currency", currency: money.currency }).format(
    money.amount / 100,
  );

export const multiplyMoney = (money: Money, factor: number): Money => ({
  amount: money.amount * factor,
  currency: money.currency,
});

/** Sums amounts that share one currency. Throws on mixed currencies instead of guessing. */
export const sumMoney = (items: Money[], currency: string): Money => {
  for (const item of items) {
    if (item.currency !== currency) {
      throw new Error(`Cannot add ${item.currency} to ${currency}`);
    }
  }
  return { amount: items.reduce((total, item) => total + item.amount, 0), currency };
};

/** Decimal string for structured data (schema.org Offer.price), e.g. 129900 -> "1299.00". */
export const toDecimalString = (money: Money): string => (money.amount / 100).toFixed(2);

const MINOR_UNITS_PER_MAJOR = 100;

/** Applies a percentage discount and rounds to whole kronor, e.g. 219000 at 20% -> 175200. */
export const applyDiscount = (amount: number, percent: number): number =>
  Math.round((amount * (100 - percent)) / 100 / MINOR_UNITS_PER_MAJOR) * MINOR_UNITS_PER_MAJOR;

/** Whole-percent saving of `price` against `compareAtPrice`; 0 when there is no real saving. */
export const discountPercent = (price: Money, compareAtPrice?: Money | null): number => {
  if (!compareAtPrice || compareAtPrice.currency !== price.currency || compareAtPrice.amount <= price.amount) return 0;
  return Math.round((1 - price.amount / compareAtPrice.amount) * 100);
};
