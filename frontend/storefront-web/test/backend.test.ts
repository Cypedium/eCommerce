import { describe, expect, it, vi } from "vitest";
import { createBackend } from "../server/lib/backend";
import { BackendError } from "../server/lib/errors";

const config = { apiBaseUrl: "https://apim.test", catalogGraphqlUrl: "https://apim.test/catalog/graphql" };
const json = (body: unknown, status = 200, type = "application/json") =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": type } });

const callOf = (mock: ReturnType<typeof vi.fn>, index = 0) => mock.mock.calls[index] as unknown as [string, RequestInit];

describe("backend client", () => {
  it("sends the bearer token and Idempotency-Key on checkout", async () => {
    const fetchMock = vi.fn(async () => json({ order: { id: "o1" } }, 201));
    const backend = createBackend(config, "token-1", fetchMock);
    const address = { fullName: "A", street: "S", postalCode: "111 22", city: "C", country: "SE", email: "a@b.test" };
    await backend.checkout("key-1", address, "http://localhost:3000/checkout/complete");

    const [url, init] = callOf(fetchMock);
    expect(url).toBe("https://apim.test/v1/checkout");
    expect(init.method).toBe("POST");
    expect(init.headers).toMatchObject({ authorization: "Bearer token-1", "idempotency-key": "key-1" });
    expect(JSON.parse(init.body as string)).toEqual({ shippingAddress: address, returnUrl: "http://localhost:3000/checkout/complete" });
  });

  it("turns a problem response into a BackendError", async () => {
    const fetchMock = vi.fn(async () =>
      json({ title: "Conflict", status: 409, detail: "Not enough stock for: Mug" }, 409, "application/problem+json"),
    );
    const backend = createBackend(config, "t", fetchMock);
    const error = await backend.getCart().catch((failure: unknown) => failure);
    expect(error).toBeInstanceOf(BackendError);
    expect((error as BackendError).status).toBe(409);
    expect((error as BackendError).problem.detail).toBe("Not enough stock for: Mug");
  });

  it("queries the catalog by operation name and returns the data", async () => {
    const fetchMock = vi.fn(async () => json({ data: { product: { id: "p1" } } }));
    const backend = createBackend(config, "t", fetchMock);
    await expect(backend.product("mug")).resolves.toEqual({ id: "p1" });
    const body = JSON.parse(callOf(fetchMock)[1].body as string);
    expect(body.operationName).toBe("Product");
    expect(body.variables).toEqual({ slug: "mug" });
    expect(body.query).toContain("stockAvailable");
    expect(body.query).toContain("credit { creator license licenseUrl sourceUrl }");
  });

  it("raises GraphQL errors", async () => {
    const fetchMock = vi.fn(async () => json({ errors: [{ message: "Forbidden", extensions: { status: 403 } }] }));
    const error = await createBackend(config, "t", fetchMock).categories().catch((failure: unknown) => failure);
    expect((error as BackendError).status).toBe(403);
  });

  it("skips the catalog call for an empty ID list", async () => {
    const fetchMock = vi.fn();
    await expect(createBackend(config, "t", fetchMock).productsByIds([])).resolves.toEqual([]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("encodes path parameters", async () => {
    const fetchMock = vi.fn(async () => json({}));
    await createBackend(config, "t", fetchMock).getOrder("a/b");
    expect(callOf(fetchMock)[0]).toBe("https://apim.test/v1/orders/a%2Fb");
  });

  it("reads an order's payment from payment-service with the shopper's token", async () => {
    const fetchMock = vi.fn(async () => json({ orderId: "o1", status: "PENDING", amount: { amount: 1, currency: "SEK" } }));
    await expect(createBackend(config, "token-1", fetchMock).getPayment("o1")).resolves.toMatchObject({ status: "PENDING" });
    const [url, init] = callOf(fetchMock);
    expect(url).toBe("https://apim.test/v1/payments/o1");
    expect(init.headers).toMatchObject({ authorization: "Bearer token-1" });
  });
});
