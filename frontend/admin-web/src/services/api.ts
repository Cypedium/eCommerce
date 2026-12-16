import type { Category, Order, OrderStatus, PickJob, Product, ProductInput } from "@shop/shared";
import { inject, type InjectionKey } from "vue";
import type { AppConfig } from "../config";
import { ApiError, type Http } from "./http";

/** Clients for the admin-facing APIs behind APIM. Shapes follow libs/contracts. */

export interface OrderFilter {
  status?: OrderStatus;
  from?: string;
  to?: string;
}

export interface StockLevel {
  productId: string;
  onHand: number;
  reserved: number;
  available: number;
}

const PRODUCT_FIELDS = `
  fragment ProductFields on Product {
    id slug sku name description stockAvailable
    images { url alt credit { creator license licenseUrl sourceUrl } }
    price { amount currency }
    compareAtPrice { amount currency }
    attributes { name value }
    categories { id slug name }
  }`;

const QUERIES = {
  Products: `query Products($first: Int) { products(first: $first) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  ProductsByIds: `query ProductsByIds($ids: [ID!]!) { productsByIds(ids: $ids) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  Categories: `query Categories { categories { id slug name } }`,
  CreateProduct: `mutation CreateProduct($input: ProductInput!) { createProduct(input: $input) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  UpdateProduct: `mutation UpdateProduct($id: ID!, $input: ProductInput!) { updateProduct(id: $id, input: $input) { ...ProductFields } } ${PRODUCT_FIELDS}`,
} as const;

const PRODUCT_PAGE_SIZE = 200;

export const createApi = (config: AppConfig, http: Http) => {
  const v1 = (path: string) => `${config.apiBaseUrl}/v1${path}`;

  const graphql = async <T>(operationName: keyof typeof QUERIES, variables: Record<string, unknown> = {}): Promise<T> => {
    const body = await http.request<{ data?: T; errors?: { message: string; extensions?: { status?: number } }[] }>(
      config.catalogGraphqlUrl,
      { method: "POST", body: JSON.stringify({ operationName, query: QUERIES[operationName], variables }) },
    );
    const [error] = body.errors ?? [];
    if (error || !body.data) {
      const status = error?.extensions?.status ?? 502;
      throw new ApiError({ title: "Catalog error", status, detail: error?.message });
    }
    return body.data;
  };

  return {
    orders: {
      list: (filter: OrderFilter = {}) => {
        const query = new URLSearchParams();
        if (filter.status) query.set("status", filter.status);
        if (filter.from) query.set("from", filter.from);
        if (filter.to) query.set("to", filter.to);
        const suffix = query.size > 0 ? `?${query}` : "";
        return http.request<Order[]>(v1(`/admin/orders${suffix}`));
      },
      get: (orderId: string) => http.request<Order>(v1(`/admin/orders/${encodeURIComponent(orderId)}`)),
    },
    catalog: {
      products: async () => (await graphql<{ products: Product[] }>("Products", { first: PRODUCT_PAGE_SIZE })).products,
      product: async (id: string) => (await graphql<{ productsByIds: Product[] }>("ProductsByIds", { ids: [id] })).productsByIds[0] ?? null,
      categories: async () => (await graphql<{ categories: Category[] }>("Categories")).categories,
      create: async (input: ProductInput) => (await graphql<{ createProduct: Product }>("CreateProduct", { input })).createProduct,
      update: async (id: string, input: ProductInput) =>
        (await graphql<{ updateProduct: Product }>("UpdateProduct", { id, input })).updateProduct,
    },
    stock: {
      set: (productId: string, onHand: number) =>
        http.request<StockLevel>(v1(`/admin/stock/${encodeURIComponent(productId)}`), {
          method: "PUT",
          body: JSON.stringify({ onHand }),
        }),
    },
    pickJobs: {
      list: () => http.request<PickJob[]>(v1("/pick-jobs")),
      claim: (jobId: string) => http.request<PickJob>(v1(`/pick-jobs/${encodeURIComponent(jobId)}/claim`), { method: "POST" }),
      packed: (jobId: string) => http.request<PickJob>(v1(`/pick-jobs/${encodeURIComponent(jobId)}/packed`), { method: "POST" }),
    },
  };
};

export type Api = ReturnType<typeof createApi>;

export const API_KEY: InjectionKey<Api> = Symbol("api");

export const useApi = (): Api => {
  const api = inject(API_KEY);
  if (!api) throw new Error("API client not provided");
  return api;
};
