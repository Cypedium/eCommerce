import type { ShippingAddress } from "@shop/shared";
import { createError, defineEventHandler, readBody } from "h3";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default defineEventHandler(async (event) => {
  const { backend } = await requireCustomer(event);
  const body = await readBody<{ idempotencyKey?: unknown; shippingAddress?: unknown }>(event);
  if (typeof body?.idempotencyKey !== "string" || !UUID.test(body.idempotencyKey)) {
    throw createError({ statusCode: 400, statusMessage: "idempotencyKey must be a UUID" });
  }
  if (typeof body.shippingAddress !== "object" || body.shippingAddress === null) {
    throw createError({ statusCode: 400, statusMessage: "shippingAddress is required" });
  }
  // order-service validates the address fields (Bean Validation) and answers with a problem on failure.
  const returnUrl = `${useRuntimeConfig(event).public.siteUrl}/checkout/complete`;
  const idempotencyKey = body.idempotencyKey;
  const address = body.shippingAddress as ShippingAddress;
  return callBackend(event, () => backend.checkout(idempotencyKey, address, returnUrl));
});
