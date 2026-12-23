import type { OrderStatus } from "./types.ts";

export type StatusTone = "neutral" | "progress" | "success" | "danger";

interface StatusInfo {
  label: string;
  tone: StatusTone;
  /** Customer-facing explanation shown on the order page. */
  description: string;
}

export const ORDER_STATUS_INFO: Record<OrderStatus, StatusInfo> = {
  PLACED: {
    label: "Order placed",
    tone: "progress",
    description: "We have your order and are reserving your items.",
  },
  STOCK_RESERVED: {
    label: "Awaiting payment",
    tone: "progress",
    description: "Your items are reserved. Waiting for the payment to be confirmed.",
  },
  PAYMENT_CAPTURED: {
    label: "Paid",
    tone: "progress",
    description: "Payment received. The warehouse is picking and packing your order.",
  },
  PACKED: {
    label: "Packed",
    tone: "progress",
    description: "Your order is packed and a shipping label is being created.",
  },
  SHIPPED: {
    label: "Shipped",
    tone: "success",
    description: "Your order is on its way.",
  },
  PAYMENT_FAILED: {
    label: "Payment failed",
    tone: "danger",
    description: "The payment did not go through, so the order was stopped and the items released.",
  },
  CANCELLED: {
    label: "Cancelled",
    tone: "danger",
    description: "This order was cancelled.",
  },
};

/** The happy path, in order. Used to draw the progress timeline. */
export const HAPPY_PATH: readonly OrderStatus[] = [
  "PLACED",
  "STOCK_RESERVED",
  "PAYMENT_CAPTURED",
  "PACKED",
  "SHIPPED",
];

const TERMINAL: ReadonlySet<OrderStatus> = new Set(["SHIPPED", "PAYMENT_FAILED", "CANCELLED"]);

export const isTerminalStatus = (status: OrderStatus): boolean => TERMINAL.has(status);

export const isFailedStatus = (status: OrderStatus): boolean =>
  ORDER_STATUS_INFO[status].tone === "danger";

export type StepState = "done" | "current" | "upcoming";

/** What a screen reader hears after each timeline step; the visual state is shown by colour and dot. */
export const STEP_STATE_TEXT: Record<StepState, string> = {
  done: "(done)",
  current: "(current status)",
  upcoming: "",
};

/** Maps an order status onto the happy-path steps for a progress timeline. */
export const timelineSteps = (
  status: OrderStatus,
): { status: OrderStatus; label: string; state: StepState }[] => {
  const reached = HAPPY_PATH.indexOf(status);
  return HAPPY_PATH.map((step, index) => {
    let state: StepState = "upcoming";
    if (reached >= 0 && index < reached) state = "done";
    if (index === reached) state = status === "SHIPPED" ? "done" : "current";
    return { status: step, label: ORDER_STATUS_INFO[step].label, state };
  });
};
