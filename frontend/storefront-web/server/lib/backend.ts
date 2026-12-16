import type { Cart, Category, CheckoutResult, Order, Product, ShippingAddress } from "@shop/shared";
import { BackendError, toProblem } from "./errors.ts";

/**
 * Client for the platform APIs behind APIM: order-service REST and catalog-service GraphQL.
 * Shapes follow libs/contracts. Every call carries a bearer token; the BFF never calls anonymously.
 */

export interface BackendConfig {
  apiBaseUrl: string;
  catalogGraphqlUrl: string;
}

type FetchLike = typeof fetch;

/** The whole MVP catalog fits in one page (130 products); pagination comes with search in P2. */
const CATALOG_PAGE_SIZE = 200;

const PRODUCT_FIELDS = `
  fragment ProductFields on Product {
    id slug sku name description stockAvailable
    images { url alt credit { creator license licenseUrl sourceUrl } }
    price { amount currency }
    compareAtPrice { amount currency }
    attributes { name value }
    categories { id slug name }
  }`;

export const CATALOG_QUERIES = {
  Products: `query Products($categorySlug: String, $first: Int) {
    products(categorySlug: $categorySlug, first: $first) { ...ProductFields }
  } ${PRODUCT_FIELDS}`,
  Product: `query Product($slug: String!) { product(slug: $slug) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  ProductsByIds: `query ProductsByIds($ids: [ID!]!) { productsByIds(ids: $ids) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  Categories: `query Categories { categories { id slug name } }`,
} as const;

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

  const graphql = async <T>(operationName: keyof typeof CATALOG_QUERIES, variables: Record<string, unknown> = {}): Promise<T> => {
    const response = await fetchImpl(config.catalogGraphqlUrl, {
      method: "POST",
      headers: headers({ "content-type": "application/json" }),
      body: JSON.stringify({ operationName, query: CATALOG_QUERIES[operationName], variables }),
    });
    if (!response.ok) throw new BackendError(response.status, await toProblem(response));
    const body = (await response.json()) as { data?: T; errors?: { message: string; extensions?: { status?: number } }[] };
    const [error] = body.errors ?? [];
    if (error || !body.data) {
      const status = error?.extensions?.status ?? 502;
      throw new BackendError(status, { title: "Catalog error", status, detail: error?.message });
    }
    return body.data;
  };

  return {
    products: async (categorySlug?: string): Promise<Product[]> =>
      (await graphql<{ products: Product[] }>("Products", { categorySlug: categorySlug ?? null, first: CATALOG_PAGE_SIZE })).products,
    product: async (slug: string): Promise<Product | null> =>
      (await graphql<{ product: Product | null }>("Product", { slug })).product,
    productsByIds: async (ids: string[]): Promise<Product[]> =>
      ids.length === 0 ? [] : (await graphql<{ productsByIds: Product[] }>("ProductsByIds", { ids })).productsByIds,
    categories: async (): Promise<Category[]> => (await graphql<{ categories: Category[] }>("Categories")).categories,

    getCart: () => rest<Cart>("GET", "/cart"),
    addCartItem: (productId: string, quantity: number) => rest<Cart>("POST", "/cart/items", { productId, quantity }),
    setCartQuantity: (productId: string, quantity: number) =>
      rest<Cart>("PATCH", `/cart/items/${encodeURIComponent(productId)}`, { quantity }),
    removeCartLine: (productId: string) => rest<Cart>("DELETE", `/cart/items/${encodeURIComponent(productId)}`),

    checkout: (idempotencyKey: string, shippingAddress: ShippingAddress, returnUrl: string) =>
      rest<CheckoutResult>("POST", "/checkout", { shippingAddress, returnUrl }, { "idempotency-key": idempotencyKey }),

    listOrders: () => rest<Order[]>("GET", "/orders"),
    getOrder: (orderId: string) => rest<Order>("GET", `/orders/${encodeURIComponent(orderId)}`),
  };
};

export type Backend = ReturnType<typeof createBackend>;
