import { defineEventHandler, getQuery } from "h3";

export default defineEventHandler(async (event) => {
  const { category } = getQuery(event);
  const backend = await catalogBackend(event);
  return callBackend(event, () => backend.products(typeof category === "string" && category ? category : undefined));
});
