import { minutesSince, type Order, type PickJob } from "@shop/shared";

/** Label retries take about 11 minutes, so an order that waits longer than this will not fix itself. */
export const STUCK_AFTER_MINUTES = 15;
/** GET /v1/pick-jobs returns at most this many jobs. A full list may leave some out. */
export const PICK_JOBS_LIMIT = 200;

export type StuckReason = "NOT_SHIPPED" | "NOT_IN_QUEUE";

export interface StuckOrder {
  order: Order;
  reason: StuckReason;
}

export const STUCK_REASON_INFO: Record<StuckReason, { label: string; advice: string }> = {
  NOT_SHIPPED: {
    label: "Packed, but not shipped",
    advice:
      "First check that integration-service and fulfillment-service are running. Then look for the order in the RabbitMQ " +
      "queues label.request.dlq and label.result.dlq. The carrier may already have booked a label: check with PostNord " +
      "before booking again, as described in the integration-service README.",
  },
  NOT_IN_QUEUE: {
    label: "Paid, but not in the pick queue",
    advice:
      "First check that fulfillment-service is running. Then look for the order in the RabbitMQ queue " +
      "fulfillment.pick.dlq and move it back to fulfillment.pick, as described in the fulfillment-service README.",
  },
};

/** How long an order has been in its status, such as "25 min", "3 h" or "2 days". */
export const waitingTime = (order: Order, now = Date.now()): string => {
  const minutes = minutesSince(order.updatedAt, now);
  if (minutes < 60) return `${minutes} min`;
  const hours = Math.floor(minutes / 60);
  if (hours < 48) return `${hours} h`;
  return `${Math.floor(hours / 24)} days`;
};

export interface StuckOrderCheck {
  stuck: StuckOrder[];
  /** Why the pick queue could not be read. `stuck` then holds only what is known without it. */
  queueFailure?: unknown;
}

/**
 * Finds orders that have stopped moving, longest wait first. A paid order may rightly wait hours for a worker, so it
 * is stuck only if it has no pick job. It may also have been packed seconds ago, so it must be missing in two checks
 * in a row: keep one checker for as long as the page is open.
 */
export const createStuckOrderCheck = (listPickJobs: () => Promise<PickJob[]>) => {
  let missingBefore = new Set<string>();

  return async (orders: Order[], now = Date.now()): Promise<StuckOrderCheck> => {
    const overdue = orders.filter((order) => minutesSince(order.updatedAt, now) >= STUCK_AFTER_MINUTES);
    const paid = overdue.filter((order) => order.status === "PAYMENT_CAPTURED");
    const stuck: StuckOrder[] = overdue
      .filter((order) => order.status === "PACKED")
      .map((order) => ({ order, reason: "NOT_SHIPPED" }));

    let queueFailure: unknown;
    if (paid.length === 0) {
      missingBefore = new Set();
    } else {
      try {
        const jobs = await listPickJobs();
        const queued = new Set(jobs.map((job) => job.orderId));
        const missing = jobs.length >= PICK_JOBS_LIMIT ? [] : paid.filter((order) => !queued.has(order.id));
        for (const order of missing) {
          if (missingBefore.has(order.id)) stuck.push({ order, reason: "NOT_IN_QUEUE" });
        }
        missingBefore = new Set(missing.map((order) => order.id));
      } catch (failure) {
        queueFailure = failure;
      }
    }

    stuck.sort((a, b) => Date.parse(a.order.updatedAt) - Date.parse(b.order.updatedAt));
    return queueFailure === undefined ? { stuck } : { stuck, queueFailure };
  };
};
