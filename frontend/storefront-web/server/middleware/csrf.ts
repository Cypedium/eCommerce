import { createError, defineEventHandler, getRequestHeader } from "h3";
import { isSameOriginRequest } from "../lib/redirects";

export default defineEventHandler((event) => {
  if (!event.path.startsWith("/api/") && !event.path.startsWith("/auth/")) return;
  const { siteUrl } = useRuntimeConfig(event).public;
  if (!isSameOriginRequest(event.method, getRequestHeader(event, "origin"), siteUrl)) {
    throw createError({ statusCode: 403, statusMessage: "Cross-site request blocked" });
  }
});
