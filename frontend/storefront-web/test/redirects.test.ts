import { describe, expect, it } from "vitest";
import { isSameOriginRequest, safeReturnTo } from "../server/lib/redirects";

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
