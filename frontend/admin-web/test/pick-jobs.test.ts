import type { PickJob } from "@shop/shared";
import { describe, expect, it } from "vitest";
import { itemCount, ordersAre, queueState } from "../src/utils/pick-jobs";

const job = (overrides: Partial<PickJob> = {}): PickJob =>
  ({
    id: "j1",
    orderNumber: "SO-1",
    status: "OPEN",
    lines: [
      { productId: "p1", sku: "A", name: "A", quantity: 2 },
      { productId: "p2", sku: "B", name: "B", quantity: 3 },
    ],
    ...overrides,
  }) as PickJob;

describe("pick-job labels", () => {
  it("counts the units across all lines", () => {
    expect(itemCount(job())).toBe(5);
    expect(itemCount(job({ lines: [] }))).toBe(0);
  });

  it("names the queue state from the worker's point of view", () => {
    expect(queueState(job(), "w1")).toBe("Open");
    expect(queueState(job({ status: "CLAIMED", claimedBy: "w1" }), "w1")).toBe("Claimed by you");
    expect(queueState(job({ status: "CLAIMED", claimedBy: "w2" }), "w1")).toBe("Claimed");
    expect(queueState(job({ status: "CLAIMED", claimedBy: "w2" }), undefined)).toBe("Claimed");
  });

  it("agrees the verb with the count", () => {
    expect(ordersAre(1)).toBe("order is");
    expect(ordersAre(0)).toBe("orders are");
    expect(ordersAre(3)).toBe("orders are");
  });
});
