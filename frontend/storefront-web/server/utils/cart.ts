import type { Cart } from "@shop/shared";
import type { H3Event } from "h3";
import { priceGuestCart } from "../lib/guest-cart";
import type { Backend } from "../lib/backend";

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
