/**
 * Only same-site relative paths may be used as a post-login destination, so the
 * login flow cannot be turned into an open redirect.
 */
export const safeReturnTo = (value: unknown, fallback = "/"): string => {
  if (typeof value !== "string") return fallback;
  if (!value.startsWith("/") || value.startsWith("//") || value.startsWith("/\\")) return fallback;
  if (/[\u0000-\u001f]/.test(value)) return fallback;
  return value;
};

/** State-changing requests must come from our own origin (defense in depth on top of SameSite=Lax). */
export const isSameOriginRequest = (method: string, origin: string | undefined, siteUrl: string): boolean => {
  if (["GET", "HEAD", "OPTIONS"].includes(method.toUpperCase())) return true;
  if (!origin) return false;
  return origin === new URL(siteUrl).origin;
};
