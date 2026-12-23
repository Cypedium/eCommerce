import { describe, expect, it } from "vitest";
import { isFailedStatus, isTerminalStatus, STEP_STATE_TEXT, timelineSteps } from "../src/order-status.ts";

describe("order status", () => {
  it("marks earlier steps done and the current one current", () => {
    const states = timelineSteps("PAYMENT_CAPTURED").map((step) => step.state);
    expect(states).toEqual(["done", "done", "current", "upcoming", "upcoming"]);
  });

  it("marks every step done once shipped", () => {
    expect(timelineSteps("SHIPPED").every((step) => step.state === "done")).toBe(true);
  });

  it("leaves the happy path upcoming for failed orders", () => {
    expect(timelineSteps("PAYMENT_FAILED").every((step) => step.state === "upcoming")).toBe(true);
  });

  it("knows terminal and failed statuses", () => {
    expect(isTerminalStatus("SHIPPED")).toBe(true);
    expect(isTerminalStatus("PACKED")).toBe(false);
    expect(isFailedStatus("PAYMENT_FAILED")).toBe(true);
    expect(isFailedStatus("SHIPPED")).toBe(false);
  });
});

describe("STEP_STATE_TEXT", () => {
  it("tells screen readers which steps are done and which is the current status", () => {
    expect(STEP_STATE_TEXT).toEqual({ done: "(done)", current: "(current status)", upcoming: "" });
  });
});
