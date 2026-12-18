import { createError, defineEventHandler, getRouterParam } from "h3";

export default defineEventHandler(async (event) => {
  const slug = getRouterParam(event, "slug") ?? "";
  // A missing product is not cached (null), so made-up slugs cannot fill the cache.
  const product = await readCatalog(event, `product:${slug}`, (catalog) => catalog.product(slug));
  if (!product) throw createError({ statusCode: 404, statusMessage: "Product not found" });
  return product;
});
