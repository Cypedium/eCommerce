import type { Payment } from "@shop/shared";
import { describe, expect, it, vi } from "vitest";
import { BackendError } from "../server/lib/errors";
import { waitForPaymentPage } from "../server/lib/payment-page";

const PAGE = { type: "redirect" as const, url: "https://klarna.test/pay/1" };
const payment = (status: Payment["status"], nextAction?: Payment["nextAction"]): Payment => ({
  orderId: "o-1",
  status,
  amount: { amount: 10000, currency: "SEK" },
  nextAction,
});
const notFound = () => new BackendError(404, { title: "Not Found", status: 404 });

/** A clock that only moves when the code under test sleeps. */
const fakeTime = () => {
  let time = 0;
  const sleep = vi.fn(async (ms: number) => {
    time += ms;
  });
  return { sleep, now: () => time };
};

/** Answers in order; the last one repeats. */
const answers = (...steps: (Payment | Error)[]) => {
  let index = 0;
  return vi.fn(async () => {
    const step = steps[Math.min(index++, steps.length - 1)]!;
    if (step instanceof Error) throw step;
    return step;
  });
};

describe("waitForPaymentPage", () => {
  it("returns the payment page as soon as payment-service has it", async () => {
    const clock = fakeTime();
    const get = answers(payment("AWAITING_SHOPPER", PAGE));
    await expect(waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 100, ...clock })).resolves.toEqual(PAGE);
    expect(clock.sleep).not.toHaveBeenCalled();
  });

  it("asks again while the payment is unknown (404) or still being prepared", async () => {
    const clock = fakeTime();
    const get = answers(notFound(), payment("PENDING"), payment("AWAITING_SHOPPER", PAGE));
    await expect(waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 100, ...clock })).resolves.toEqual(PAGE);
    expect(get).toHaveBeenCalledTimes(3);
    expect(clock.sleep).toHaveBeenCalledTimes(2);
  });

  it.each(["AUTHORIZED", "CAPTURED", "FAILED"] as const)("returns nothing for a %s payment", async (status) => {
    const get = answers(payment(status));
    await expect(waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 100, ...fakeTime() })).resolves.toBeUndefined();
  });

  it("gives up with a 503 the shopper can retry after the timeout", async () => {
    const clock = fakeTime();
    const get = answers(notFound());
    const error = await waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 300, ...clock }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(BackendError);
    expect((error as BackendError).status).toBe(503);
    expect((error as BackendError).problem.detail).toMatch(/order is placed/);
    expect(get).toHaveBeenCalledTimes(4); // at 0, 300, 600 and 900 ms; 1200 would pass the deadline
  });

  it("passes other API failures on at once", async () => {
    const failure = new BackendError(500, { title: "Internal Server Error", status: 500 });
    const get = answers(failure);
    await expect(waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 100, ...fakeTime() })).rejects.toBe(failure);
    expect(get).toHaveBeenCalledTimes(1);
  });

  it("passes network errors on at once", async () => {
    const failure = new TypeError("fetch failed");
    await expect(
      waitForPaymentPage(answers(failure), { timeoutMs: 1000, intervalMs: 100, ...fakeTime() }),
    ).rejects.toBe(failure);
  });

  it("sleeps for real by default", async () => {
    vi.useFakeTimers();
    try {
      const get = answers(notFound(), payment("AWAITING_SHOPPER", PAGE));
      const result = waitForPaymentPage(get, { timeoutMs: 1000, intervalMs: 100 });
      await vi.advanceTimersByTimeAsync(100);
      await expect(result).resolves.toEqual(PAGE);
    } finally {
      vi.useRealTimers();
    }
  });
});
