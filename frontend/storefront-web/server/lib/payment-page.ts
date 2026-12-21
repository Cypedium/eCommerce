import type { CheckoutResult, Payment } from "@shop/shared";
import { BackendError } from "./errors.ts";

export interface PaymentWaitOptions {
  /** Give up after this long. */
  timeoutMs: number;
  /** Pause between two status reads. */
  intervalMs: number;
  sleep?: (ms: number) => Promise<void>;
  now?: () => number;
}

/** payment-service prepares the Klarna session within a second or two of checkout (ADR 0005). */
export const PAYMENT_WAIT: PaymentWaitOptions = { timeoutMs: 10_000, intervalMs: 300 };

const defaultSleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

/**
 * Waits until payment-service has the shopper's payment page, after order-service has placed the order (ADR 0005).
 * - 404 (order.placed not consumed yet) and PENDING mean "not yet": ask again.
 * - nextAction present: the page to send the shopper to.
 * - Any other status (AUTHORIZED, CAPTURED, FAILED): nothing left to pay, so undefined; the order page shows the rest.
 * Throws a 503 BackendError on timeout, and passes any other API failure on. The checkout page then shows the error,
 * and trying again with the same Idempotency-Key returns the same order and waits again.
 */
export const waitForPaymentPage = async (
  getPayment: () => Promise<Payment>,
  { timeoutMs, intervalMs, sleep = defaultSleep, now = Date.now }: PaymentWaitOptions,
): Promise<CheckoutResult["nextAction"]> => {
  const deadline = now() + timeoutMs;
  for (;;) {
    try {
      const payment = await getPayment();
      if (payment.nextAction) return payment.nextAction;
      if (payment.status !== "PENDING") return undefined;
    } catch (error) {
      if (!(error instanceof BackendError) || error.status !== 404) throw error;
    }
    if (now() + intervalMs > deadline) {
      throw new BackendError(503, {
        title: "Payment not ready",
        status: 503,
        detail: "Your order is placed, but the payment page is not ready yet. Try again in a moment.",
      });
    }
    await sleep(intervalMs);
  }
};
