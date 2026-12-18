import { defineEventHandler, getQuery } from "h3";

/**
 * Product list. Answers `ProductSummary[]` by default, which is all a product card needs and about half the size;
 * `?view=full` answers whole products, for the photo-credits page.
 */
export default defineEventHandler((event) => {
  const { category, view } = getQuery(event);
  const slug = typeof category === "string" && category ? category : undefined;
  if (view === "full") return readCatalog(event, `products-full:${slug ?? ""}`, (catalog) => catalog.products(slug));
  return readCatalog(event, `products:${slug ?? ""}`, (catalog) => catalog.productSummaries(slug));
});
