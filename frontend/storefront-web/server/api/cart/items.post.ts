import { createError, defineEventHandler, readBody } from "h3";
import { addGuestLine } from "../../lib/guest-cart";

export default defineEventHandler(async (event) => {
  const body = await readBody<{ productId?: unknown; quantity?: unknown }>(event);
  if (typeof body?.productId !== "string" || !body.productId) {
    throw createError({ statusCode: 400, statusMessage: "productId is required" });
  }
  const productId = body.productId;
  const quantity = requireQuantity(body.quantity);
  return withCart(
    event,
    (backend) => backend.addCartItem(productId, quantity),
    (session) => {
      session.record.guestCart = addGuestLine(session.record.guestCart, productId, quantity);
    },
  );
});
