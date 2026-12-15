import { createError, defineEventHandler, getRouterParam } from "h3";

export default defineEventHandler(async (event) => {
  const slug = getRouterParam(event, "slug") ?? "";
  const backend = await catalogBackend(event);
  const product = await callBackend(event, () => backend.product(slug));
  if (!product) throw createError({ statusCode: 404, statusMessage: "Product not found" });
  return product;
});
