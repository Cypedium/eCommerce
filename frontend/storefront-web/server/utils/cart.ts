import type { Cart } from "@shop/shared";
import { createError, type H3Event } from "h3";
import { parseQuantity, priceGuestCart } from "../lib/guest-cart";
import type { Backend } from "../lib/backend";

export const requireQuantity = (value: unknown): number => {
  const quantity = parseQuantity(value);
  if (quantity === null) throw createError({ statusCode: 400, statusMessage: "quantity must be a whole number from 1 to 99" });
  return quantity;
};

/** Signed-in shoppers use the order-service cart; everyone else uses the session's guest cart. */
export const withCart = async (
  event: H3Event,
  forShopper: (backend: Backend) => Promise<Cart>,
  forGuest: (session: LoadedSession) => void,
): Promise<Cart> => {
  const signedIn = await getSignedIn(event);
  if (signedIn) {
    const { backend } = await requireCustomer(event);
    return callBackend(event, () => forShopper(backend));
  }
  const session = await loadSession(event);
  forGuest(session);
  await saveSession(session);
  // Not cached: the cart shows current prices and stock.
  const products = await callCatalog(event, (catalog) =>
    catalog.productsByIds(session.record.guestCart.map((line) => line.productId)),
  );
  return priceGuestCart(session.record.guestCart, products);
};
