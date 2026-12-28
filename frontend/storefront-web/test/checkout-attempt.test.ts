import { describe, expect, it } from "vitest";
import { createCheckoutAttempt } from "../app/utils/checkout-attempt";

const attempt = () => {
  let count = 0;
  return createCheckoutAttempt(() => `key-${++count}`);
};

describe("checkout attempt", () => {
  it.each([undefined, 400, 500, 503])("repeats the key when the outcome is unknown or fixable (%s)", (status) => {
    const checkout = attempt();
    checkout.failed(status);
    expect(checkout.key()).toBe("key-1");
  });

  it("starts a new attempt after a 409", () => {
    const checkout = attempt();
    checkout.failed(409);
    expect(checkout.key()).toBe("key-2");
    expect(checkout.key()).toBe("key-2");
  });

  it("uses a UUID by default", () => {
    expect(createCheckoutAttempt().key()).toMatch(/^[0-9a-f-]{36}$/);
  });
});
