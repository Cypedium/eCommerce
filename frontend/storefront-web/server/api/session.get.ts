import { defineEventHandler } from "h3";

export default defineEventHandler(async (event) => {
  const signedIn = await getSignedIn(event);
  return { user: signedIn?.user ?? null };
});
