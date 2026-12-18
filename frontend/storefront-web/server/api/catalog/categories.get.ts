import { defineEventHandler } from "h3";

export default defineEventHandler((event) => readCatalog(event, "categories", (catalog) => catalog.categories()));
