import type { Role } from "@shop/shared";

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

/** Where staff land in admin-web. Admin comes first, as in admin-web's own `homeFor`. */
const staffHome = (roles: readonly Role[]): string => (roles.includes("admin") ? "/orders" : "/warehouse");

/** Staff have nothing to do in the shop, unless they are customers too: they work in admin-web. */
export const belongsInAdminWeb = (roles: readonly Role[]): boolean =>
  (roles.includes("admin") || roles.includes("warehouse")) && !roles.includes("customer");

/**
 * Where the browser goes after sign-in. Staff go straight to admin-web (admins to the orders, warehouse staff to the
 * pick queue), where the identity provider's session signs them in without the login form. The admin-web URL comes
 * from configuration, never from the request, so this is no open redirect.
 */
export const postLoginRedirect = (roles: readonly Role[], returnTo: string, adminWebUrl: string): string =>
  belongsInAdminWeb(roles) ? new URL(staffHome(roles), adminWebUrl).toString() : returnTo;

/** State-changing requests must come from our own origin (defense in depth on top of SameSite=Lax). */
export const isSameOriginRequest = (method: string, origin: string | undefined, siteUrl: string): boolean => {
  if (["GET", "HEAD", "OPTIONS"].includes(method.toUpperCase())) return true;
  if (!origin) return false;
  return origin === new URL(siteUrl).origin;
};
