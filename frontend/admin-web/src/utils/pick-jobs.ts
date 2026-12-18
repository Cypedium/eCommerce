import type { PickJob } from "@shop/shared";

/** Units to pick for a job, across all its lines. */
export const itemCount = (job: PickJob): number => job.lines.reduce((count, line) => count + line.quantity, 0);

/** The job's state as the warehouse queue shows it. */
export const queueState = (job: PickJob, userSub: string | undefined): string => {
  if (job.status === "OPEN") return "Open";
  return job.claimedBy === userSub ? "Claimed by you" : "Claimed";
};

/** "order is" or "orders are", to follow a count in the waiting summary. */
export const ordersAre = (count: number): string => (count === 1 ? "order is" : "orders are");
