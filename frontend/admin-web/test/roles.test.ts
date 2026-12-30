import { describe, expect, it } from "vitest";
import { checkAccess, homeFor, rolesFromClaims, userFromClaims } from "../src/auth/roles";

const admin = { sub: "a", email: "a@test", name: "A", roles: ["admin" as const] };
const warehouse = { sub: "w", email: "w@test", name: "W", roles: ["warehouse" as const] };
const customer = { sub: "c", email: "c@test", name: "C", roles: ["customer" as const] };

describe("role-based routes", () => {
  it("allows public routes for everyone", () => {
    expect(checkAccess(undefined, null)).toBe("allow");
    expect(checkAccess([], null)).toBe("allow");
  });

  it("asks a signed-out user to sign in", () => {
    expect(checkAccess(["admin"], null)).toBe("login");
  });

  it("forbids a customer from admin and warehouse routes", () => {
    expect(checkAccess(["admin"], customer)).toBe("forbidden");
    expect(checkAccess(["warehouse"], customer)).toBe("forbidden");
  });

  it("keeps warehouse staff out of admin routes and lets them into the pick queue", () => {
    expect(checkAccess(["admin"], warehouse)).toBe("forbidden");
    expect(checkAccess(["warehouse"], warehouse)).toBe("allow");
    expect(checkAccess(["admin"], admin)).toBe("allow");
  });

  it("sends each role to its start page", () => {
    expect(homeFor(admin)).toBe("/orders");
    expect(homeFor(warehouse)).toBe("/warehouse");
    expect(homeFor(customer)).toBe("/forbidden");
  });

  it("reads roles from Entra and Keycloak claims", () => {
    expect(rolesFromClaims({ roles: ["warehouse", "other"] })).toEqual(["warehouse"]);
    expect(rolesFromClaims({ realm_access: { roles: ["admin"] } })).toEqual(["admin"]);
    expect(userFromClaims({ sub: "x", email: "x@test", roles: ["admin"] }).name).toBe("x@test");
  });
});
