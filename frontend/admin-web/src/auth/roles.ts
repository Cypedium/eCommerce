import type { Role, SessionUser } from "@shop/shared";

const KNOWN_ROLES: readonly Role[] = ["customer", "admin", "warehouse"];

/** Reads roles from Entra (`roles`) or Keycloak (`realm_access.roles`) claims. */
export const rolesFromClaims = (claims: Record<string, unknown>): Role[] => {
  const realmAccess = claims.realm_access as { roles?: unknown } | undefined;
  const raw = [
    ...(Array.isArray(claims.roles) ? claims.roles : []),
    ...(Array.isArray(realmAccess?.roles) ? realmAccess.roles : []),
  ];
  return KNOWN_ROLES.filter((role) => raw.includes(role));
};

export const userFromClaims = (claims: Record<string, unknown>): SessionUser => ({
  sub: String(claims.sub ?? ""),
  email: String(claims.email ?? ""),
  name: String(claims.name ?? claims.preferred_username ?? claims.email ?? ""),
  roles: rolesFromClaims(claims),
});

export type Access = "allow" | "login" | "forbidden";

/** Decides whether a user may open a route that needs one of `required`. */
export const checkAccess = (required: readonly Role[] | undefined, user: SessionUser | null): Access => {
  if (!required || required.length === 0) return "allow";
  if (!user) return "login";
  return required.some((role) => user.roles.includes(role)) ? "allow" : "forbidden";
};

/**
 * Where the identity provider sends the browser after sign-out. Warehouse staff sign in on the storefront, so they
 * go back to it; everyone else (and everyone, when no storefront is configured) returns to admin-web.
 */
export const postLogoutUrlFor = (user: SessionUser | null, storefrontUrl: string | undefined): string | undefined =>
  storefrontUrl && user?.roles.includes("warehouse") && !user.roles.includes("admin") ? `${storefrontUrl}/` : undefined;

/** Where a user lands after sign-in: admins on the order dashboard, warehouse staff on the pick queue. */
export const homeFor = (user: SessionUser | null): string => {
  if (user?.roles.includes("admin")) return "/orders";
  if (user?.roles.includes("warehouse")) return "/warehouse";
  return "/forbidden";
};
