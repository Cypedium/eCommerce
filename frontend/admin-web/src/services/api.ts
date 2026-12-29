import { createCatalogClient, type GraphqlResponse, type Order, type OrderStatus, type PickJob } from "@shop/shared";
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

export const createApi = (config: AppConfig, http: Http) => {
  const v1 = (path: string) => `${config.apiBaseUrl}/v1${path}`;

  const catalog = createCatalogClient(
    (body) => http.request<GraphqlResponse>(config.catalogGraphqlUrl, { method: "POST", body }),
    (problem) => new ApiError(problem),
  );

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
      products: () => catalog.products(),
      product: catalog.productForEdit,
      categories: catalog.categories,
      create: catalog.createProduct,
      update: catalog.updateProduct,
    },
    stock: {
      get: (productId: string) => http.request<StockLevel>(v1(`/admin/stock/${encodeURIComponent(productId)}`)),
      /** Refused with 409 when expectedOnHand, the value the admin saw, is no longer the current one. */
      set: (productId: string, onHand: number, expectedOnHand: number) =>
        http.request<StockLevel>(v1(`/admin/stock/${encodeURIComponent(productId)}`), {
          method: "PUT",
          body: JSON.stringify({ onHand, expectedOnHand }),
        }),
    },
    pickJobs: {
      list: () => http.request<PickJob[]>(v1("/pick-jobs")),
      claim: (jobId: string) => http.request<PickJob>(v1(`/pick-jobs/${encodeURIComponent(jobId)}/claim`), { method: "POST" }),
      release: (jobId: string) =>
        http.request<PickJob>(v1(`/pick-jobs/${encodeURIComponent(jobId)}/release`), { method: "POST" }),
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
