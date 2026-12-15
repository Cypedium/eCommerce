import { defineEventHandler, getRouterParam, readBody } from "h3";
import { setGuestQuantity } from "../../../lib/guest-cart";

export default defineEventHandler(async (event) => {
  const productId = getRouterParam(event, "productId") ?? "";
  const body = await readBody<{ quantity?: unknown }>(event);
  const quantity = requireQuantity(body?.quantity);
  return withCart(
    event,
    (backend) => backend.setCartQuantity(productId, quantity),
    (session) => {
      session.record.guestCart = setGuestQuantity(session.record.guestCart, productId, quantity);
    },
  );
});
