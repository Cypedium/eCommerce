import { defineEventHandler, getRouterParam } from "h3";

export default defineEventHandler(async (event) => {
  const { backend } = await requireCustomer(event);
  const orderId = getRouterParam(event, "id") ?? "";
  return callBackend(event, () => backend.getOrder(orderId));
});
