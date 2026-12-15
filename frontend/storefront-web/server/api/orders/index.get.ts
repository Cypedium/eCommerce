import { defineEventHandler } from "h3";

export default defineEventHandler(async (event) => {
  const { backend } = await requireCustomer(event);
  return callBackend(event, () => backend.listOrders());
});
