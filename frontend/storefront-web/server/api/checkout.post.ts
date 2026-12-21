import { parseCheckoutRequest, type CheckoutResult } from "@shop/shared";
import { defineEventHandler } from "h3";
import { PAYMENT_WAIT, waitForPaymentPage } from "../lib/payment-page";

export default defineEventHandler(async (event): Promise<CheckoutResult> => {
  const { backend } = await requireCustomer(event);
  // The same rules the checkout form shows; order-service checks the address again (Bean Validation).
  const { idempotencyKey, shippingAddress } = await readParsedBody(event, parseCheckoutRequest);
  const returnUrl = `${useRuntimeConfig(event).public.siteUrl}/checkout/complete`;
  return callBackend(event, async () => {
    const result = await backend.checkout(idempotencyKey, shippingAddress, returnUrl);
    if (result.nextAction) return result;
    // payment-service prepares the provider's page once it has consumed order.placed (ADR 0005), so the browser gets
    // one answer with the page to go to, as before.
    const nextAction = await waitForPaymentPage(() => backend.getPayment(result.order.id), PAYMENT_WAIT);
    return nextAction ? { ...result, nextAction } : result;
  });
});
