import { describe, expect, it } from "vitest";
import { belongsInAdminWeb, isSameOriginRequest, postLoginRedirect, safeReturnTo } from "../server/lib/redirects";

describe("safeReturnTo", () => {
  it("keeps same-site paths", () => {
    expect(safeReturnTo("/checkout")).toBe("/checkout");
    expect(safeReturnTo("/orders/1?placed=1")).toBe("/orders/1?placed=1");
  });

  it.each(["https://evil.test", "//evil.test", "/\\evil.test", "checkout", "/a\nb", 42, undefined])(
    "falls back for %s",
    (value) => {
      expect(safeReturnTo(value)).toBe("/");
    },
  );
});

describe("isSameOriginRequest", () => {
  const site = "http://localhost:3000";

  it("allows safe methods from anywhere", () => {
    expect(isSameOriginRequest("GET", undefined, site)).toBe(true);
  });

  it("allows state changes only from the site origin", () => {
    expect(isSameOriginRequest("POST", "http://localhost:3000", site)).toBe(true);
    expect(isSameOriginRequest("POST", "https://evil.test", site)).toBe(false);
    expect(isSameOriginRequest("DELETE", undefined, site)).toBe(false);
  });
});

describe("postLoginRedirect", () => {
  const admin = "http://localhost:5174";

  it("sends warehouse staff to the admin-web pick queue", () => {
    expect(postLoginRedirect(["warehouse"], "/checkout", admin)).toBe("http://localhost:5174/warehouse");
    expect(postLoginRedirect(["warehouse"], "/", `${admin}/`)).toBe("http://localhost:5174/warehouse");
  });

  it.each([[["customer"]], [["customer", "warehouse"]], [["admin"]], [[]]] as const)(
    "keeps %j on the requested shop page",
    (roles) => {
      expect(postLoginRedirect(roles, "/orders", admin)).toBe("/orders");
    },
  );
});

describe("belongsInAdminWeb", () => {
  it("is true only for warehouse staff who are not also customers", () => {
    expect(belongsInAdminWeb(["warehouse"])).toBe(true);
    expect(belongsInAdminWeb(["customer", "warehouse"])).toBe(false);
    expect(belongsInAdminWeb(["admin"])).toBe(false);
  });
});
