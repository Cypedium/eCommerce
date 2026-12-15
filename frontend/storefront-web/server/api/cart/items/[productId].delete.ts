import { defineEventHandler, getRouterParam } from "h3";
import { removeGuestLine } from "../../../lib/guest-cart";

export default defineEventHandler((event) => {
  const productId = getRouterParam(event, "productId") ?? "";
  return withCart(
    event,
    (backend) => backend.removeCartLine(productId),
    (session) => {
      session.record.guestCart = removeGuestLine(session.record.guestCart, productId);
    },
  );
});
