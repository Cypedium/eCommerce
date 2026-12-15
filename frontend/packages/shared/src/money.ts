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
