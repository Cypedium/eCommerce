import {
  createCatalogClient,
  type Cart,
  type CheckoutResult,
  type GraphqlResponse,
  type Order,
  type Payment,
  type ShippingAddress,
} from "@shop/shared";
import { BackendError, toProblem } from "./errors.ts";

/**
 * Client for the platform APIs behind APIM: order-service and payment-service REST, catalog-service GraphQL.
 * Shapes follow libs/contracts. Every call carries a bearer token; the BFF never calls anonymously.
 */

export interface BackendConfig {
  apiBaseUrl: string;
  catalogGraphqlUrl: string;
}

type FetchLike = typeof fetch;

export const createBackend = (config: BackendConfig, accessToken: string, fetchImpl: FetchLike = fetch) => {
  const headers = (extra: Record<string, string> = {}): Record<string, string> => ({
    authorization: `Bearer ${accessToken}`,
    accept: "application/json",
    ...extra,
  });

  const rest = async <T>(method: string, path: string, body?: unknown, extraHeaders?: Record<string, string>): Promise<T> => {
    const response = await fetchImpl(`${config.apiBaseUrl}/v1${path}`, {
      method,
      headers: headers(body === undefined ? extraHeaders : { "content-type": "application/json", ...extraHeaders }),
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (!response.ok) throw new BackendError(response.status, await toProblem(response));
    return (await response.json()) as T;
  };

  const catalog = createCatalogClient(
    async (body) => {
      const response = await fetchImpl(config.catalogGraphqlUrl, {
        method: "POST",
        headers: headers({ "content-type": "application/json" }),
        body,
      });
      if (!response.ok) throw new BackendError(response.status, await toProblem(response));
      return (await response.json()) as GraphqlResponse;
    },
    (problem) => new BackendError(problem.status, problem),
  );

  return {
    // Catalog reads only: the BFF never changes the catalog.
    products: catalog.products,
    productSummaries: catalog.productSummaries,
    product: catalog.productBySlug,
    productsByIds: catalog.productsByIds,
    categories: catalog.categories,

    getCart: () => rest<Cart>("GET", "/cart"),
    addCartItem: (productId: string, quantity: number) => rest<Cart>("POST", "/cart/items", { productId, quantity }),
    setCartQuantity: (productId: string, quantity: number) =>
      rest<Cart>("PATCH", `/cart/items/${encodeURIComponent(productId)}`, { quantity }),
    removeCartLine: (productId: string) => rest<Cart>("DELETE", `/cart/items/${encodeURIComponent(productId)}`),

    checkout: (idempotencyKey: string, shippingAddress: ShippingAddress, returnUrl: string) =>
      rest<CheckoutResult>("POST", "/checkout", { shippingAddress, returnUrl }, { "idempotency-key": idempotencyKey }),

    listOrders: () => rest<Order[]>("GET", "/orders"),
    getOrder: (orderId: string) => rest<Order>("GET", `/orders/${encodeURIComponent(orderId)}`),

    /** payment-service: 404 until it has consumed order.placed. */
    getPayment: (orderId: string) => rest<Payment>("GET", `/payments/${encodeURIComponent(orderId)}`),
  };
};

export type Backend = ReturnType<typeof createBackend>;
