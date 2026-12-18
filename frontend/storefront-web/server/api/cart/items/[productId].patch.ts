import { parseSetCartQuantity } from "@shop/shared";
import { defineEventHandler, getRouterParam } from "h3";
import { setGuestQuantity } from "../../../lib/guest-cart";

export default defineEventHandler(async (event) => {
  const productId = getRouterParam(event, "productId") ?? "";
  const { quantity } = await readParsedBody(event, parseSetCartQuantity);
  return withCart(
    event,
    (backend) => backend.setCartQuantity(productId, quantity),
    (session) => {
      session.record.guestCart = setGuestQuantity(session.record.guestCart, productId, quantity);
    },
  );
});
