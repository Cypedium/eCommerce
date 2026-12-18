import { defineEventHandler, getQuery } from "h3";

export default defineEventHandler((event) => {
  const { category } = getQuery(event);
  const slug = typeof category === "string" && category ? category : undefined;
  return readCatalog(event, `products:${slug ?? ""}`, (catalog) => catalog.products(slug));
});
