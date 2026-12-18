import { parseAddCartItem } from "@shop/shared";
import { defineEventHandler } from "h3";
import { addGuestLine } from "../../lib/guest-cart";

export default defineEventHandler(async (event) => {
  const { productId, quantity } = await readParsedBody(event, parseAddCartItem);
  return withCart(
    event,
    (backend) => backend.addCartItem(productId, quantity),
    (session) => {
      session.record.guestCart = addGuestLine(session.record.guestCart, productId, quantity);
    },
  );
});
