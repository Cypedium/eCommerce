import { defineEventHandler } from "h3";

export default defineEventHandler((event) =>
  withCart(event, (backend) => backend.getCart(), () => undefined),
);
