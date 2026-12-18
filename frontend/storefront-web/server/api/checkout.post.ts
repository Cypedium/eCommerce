import { parseCheckoutRequest } from "@shop/shared";
import { defineEventHandler } from "h3";

export default defineEventHandler(async (event) => {
  const { backend } = await requireCustomer(event);
  // The same rules the checkout form shows; order-service checks the address again (Bean Validation).
  const { idempotencyKey, shippingAddress } = await readParsedBody(event, parseCheckoutRequest);
  const returnUrl = `${useRuntimeConfig(event).public.siteUrl}/checkout/complete`;
  return callBackend(event, () => backend.checkout(idempotencyKey, shippingAddress, returnUrl));
});
