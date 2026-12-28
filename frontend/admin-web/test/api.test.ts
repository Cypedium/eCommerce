import { describe, expect, it, vi } from "vitest";
import { parseConfig } from "../src/config";
import { createApi, useApi } from "../src/services/api";
import { ApiError, createHttp, errorMessage } from "../src/services/http";

const config = parseConfig({
  apiBaseUrl: "https://apim.test/",
  catalogGraphqlUrl: "https://apim.test/catalog/graphql",
  oidcAuthority: "https://idp.test",
  oidcClientId: "admin-web",
});
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const callOf = (mock: ReturnType<typeof vi.fn>, index = 0) => mock.mock.calls[index] as unknown as [string, RequestInit];

describe("runtime config", () => {
  it("trims trailing slashes", () => {
    expect(config.apiBaseUrl).toBe("https://apim.test");
  });

  it("names missing keys", () => {
    expect(() => parseConfig({ apiBaseUrl: "x" })).toThrow(/catalogGraphqlUrl, oidcAuthority, oidcClientId/);
  });
});

describe("http client", () => {
  it("sends the bearer token", async () => {
    const fetchMock = vi.fn(async () => json([]));
    await createApi(config, createHttp(() => "tok", fetchMock)).pickJobs.list();
    const [url, init] = callOf(fetchMock);
    expect(url).toBe("https://apim.test/v1/pick-jobs");
    expect(new Headers(init.headers).get("authorization")).toBe("Bearer tok");
  });

  it("does not call the API without a token", async () => {
    const fetchMock = vi.fn();
    const error = await createHttp(() => null, fetchMock).request("/x").catch((failure: unknown) => failure);
    expect((error as ApiError).status).toBe(401);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("turns problem responses into ApiError with a readable message", async () => {
    const fetchMock = vi.fn(async () => json({ title: "Conflict", status: 409, detail: "Another worker has claimed this job" }, 409));
    const error = await createApi(config, createHttp(() => "t", fetchMock)).pickJobs.claim("j1").catch((failure: unknown) => failure);
    expect(error).toBeInstanceOf(ApiError);
    expect(errorMessage(error)).toBe("Another worker has claimed this job");
  });

  it("explains a 403 in plain words", () => {
    expect(errorMessage(new ApiError({ title: "Forbidden", status: 403 }))).toBe("You do not have access to this.");
  });

  it("reports network failures", async () => {
    const fetchMock = vi.fn(async () => {
      throw new TypeError("fetch failed");
    });
    const error = await createHttp(() => "t", fetchMock).request("/x").catch((failure: unknown) => failure);
    expect((error as ApiError).status).toBe(0);
  });
});

describe("admin api", () => {
  it("passes order filters as query parameters", async () => {
    const fetchMock = vi.fn(async () => json([]));
    await createApi(config, createHttp(() => "t", fetchMock)).orders.list({ status: "PAYMENT_FAILED", from: "2026-12-01" });
    expect(callOf(fetchMock)[0]).toBe("https://apim.test/v1/admin/orders?status=PAYMENT_FAILED&from=2026-12-01");
  });

  it("sets stock with PUT", async () => {
    const fetchMock = vi.fn(async () => json({ productId: "p1", onHand: 10, reserved: 0, available: 10 }));
    await createApi(config, createHttp(() => "t", fetchMock)).stock.set("p1", 10, 7);
    const [url, init] = callOf(fetchMock);
    expect(url).toBe("https://apim.test/v1/admin/stock/p1");
    expect(init.method).toBe("PUT");
    expect(JSON.parse(init.body as string)).toEqual({ onHand: 10, expectedOnHand: 7 });
  });

  it("reads the stock level", async () => {
    const level = { productId: "p1", onHand: 10, reserved: 2, available: 8 };
    const fetchMock = vi.fn(async () => json(level));
    expect(await createApi(config, createHttp(() => "t", fetchMock)).stock.get("p1")).toEqual(level);
    expect(callOf(fetchMock)[0]).toBe("https://apim.test/v1/admin/stock/p1");
  });

  it("sends catalog mutations as named GraphQL operations", async () => {
    const fetchMock = vi.fn(async () => json({ data: { updateProduct: { id: "p1" } } }));
    const input = {
      slug: "a",
      sku: "A",
      name: "A",
      description: "A",
      priceAmount: 100,
      currency: "SEK",
      categorySlugs: [],
      images: [],
      attributes: [],
    };
    await createApi(config, createHttp(() => "t", fetchMock)).catalog.update("p1", input, 3);
    const body = JSON.parse(callOf(fetchMock)[1].body as string);
    expect(body.operationName).toBe("UpdateProduct");
    expect(body.variables).toEqual({ id: "p1", input, expectedVersion: 3 });
  });

  it("raises GraphQL errors as ApiError", async () => {
    const fetchMock = vi.fn(async () => json({ errors: [{ message: "Requires admin", extensions: { status: 403 } }] }));
    const error = await createApi(config, createHttp(() => "t", fetchMock)).catalog.categories().catch((failure: unknown) => failure);
    expect((error as ApiError).status).toBe(403);
  });

  it("reads one order and the catalog with the right operations", async () => {
    const fetchMock = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
      if (!String(input).endsWith("/graphql")) return json({ id: "o 1" });
      const { operationName } = JSON.parse(init!.body as string) as { operationName: string };
      if (operationName === "Products") return json({ data: { products: [{ id: "p1" }] } });
      if (operationName === "ProductForEdit") return json({ data: { productsByIds: [] } });
      return json({ data: { createProduct: { id: "p2" } } });
    });
    const api = createApi(config, createHttp(() => "t", fetchMock));
    await api.orders.get("o 1");
    expect(callOf(fetchMock)[0]).toBe("https://apim.test/v1/admin/orders/o%201");
    expect(await api.catalog.products()).toEqual([{ id: "p1" }]);
    expect(JSON.parse(callOf(fetchMock, 1)[1].body as string).variables).toEqual({ categorySlug: null, first: 200 });
    expect(await api.catalog.product("missing")).toBeNull();
    expect(await api.catalog.create({} as never)).toEqual({ id: "p2" });
  });

  it("lists, claims, releases and packs pick jobs", async () => {
    const fetchMock = vi.fn(async () => json([]));
    const api = createApi(config, createHttp(() => "t", fetchMock));
    await api.pickJobs.list();
    await api.pickJobs.claim("job/1");
    await api.pickJobs.release("job/1");
    await api.pickJobs.packed("job/1");
    expect(fetchMock.mock.calls.map((call) => [(call as unknown as [string, RequestInit])[0], (call as unknown as [string, RequestInit])[1]?.method ?? "GET"])).toEqual([
      ["https://apim.test/v1/pick-jobs", "GET"],
      ["https://apim.test/v1/pick-jobs/job%2F1/claim", "POST"],
      ["https://apim.test/v1/pick-jobs/job%2F1/release", "POST"],
      ["https://apim.test/v1/pick-jobs/job%2F1/packed", "POST"],
    ]);
  });

  it("fails clearly when a component asks for the API without a provider", () => {
    expect(() => useApi()).toThrow(/not provided/);
  });
});
