import { defineEventHandler } from "h3";

export default defineEventHandler(async (event) => {
  const backend = await catalogBackend(event);
  return callBackend(event, () => backend.categories());
});
