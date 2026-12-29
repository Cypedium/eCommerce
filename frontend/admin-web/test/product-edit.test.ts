// @vitest-environment happy-dom
import type { EditableProduct } from "@shop/shared";
import { flushPromises, mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { API_KEY, type Api } from "../src/services/api";
import { ApiError } from "../src/services/http";
import ProductEditView from "../src/views/ProductEditView.vue";

const product = (version: number, name = "Wool blanket"): EditableProduct => ({
  id: "p1",
  slug: "wool-blanket",
  sku: "HOM-BLK",
  name,
  description: "Warm.",
  images: [],
  price: { amount: 129950, currency: "SEK" },
  attributes: [],
  categories: [{ id: "c1", slug: "home", name: "Home" }],
  stockAvailable: 3,
  version,
});

const open = async (path: string, catalog: Record<string, unknown>) => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/products", component: { template: "<div />" } },
      { path: "/products/new", name: "product-new", component: ProductEditView },
      { path: "/products/:id", name: "product-edit", component: ProductEditView },
    ],
  });
  await router.push(path);
  const api = {
    catalog: { categories: async () => [{ id: "c1", slug: "home", name: "Home" }], ...catalog },
    stock: { get: async () => ({ productId: "p1", onHand: 3, reserved: 0, available: 3 }) },
  } as unknown as Api;
  const view = mount(ProductEditView, { global: { plugins: [router], provide: { [API_KEY as symbol]: api } } });
  await flushPromises();
  const save = async (name: string) => {
    await view.get("#name").setValue(name);
    await view.findAll("form")[0]!.trigger("submit");
    await flushPromises();
  };
  return { view, save };
};

describe("product form", () => {
  it("saves against the version it loaded, then against the one it got back", async () => {
    const update = vi.fn().mockResolvedValueOnce(product(5, "Blanket")).mockResolvedValueOnce(product(6, "Throw"));
    const { save } = await open("/products/p1", { product: async () => product(4), update });
    await save("Blanket");
    await save("Throw");
    expect(update.mock.calls.map(([id, input, version]) => [id, input.name, version])).toEqual([
      ["p1", "Blanket", 4],
      ["p1", "Throw", 5],
    ]);
  });

  it("explains a refused save and keeps what the admin typed", async () => {
    const update = vi.fn().mockRejectedValue(new ApiError({ title: "Catalog error", status: 502, detail: "Someone else changed this product" }));
    const { view, save } = await open("/products/p1", { product: async () => product(4), update });
    await save("Blanket");
    expect(view.get("[role=alert]").text()).toBe("Someone else changed this product");
    expect((view.get("#name").element as HTMLInputElement).value).toBe("Blanket");
  });

  it("cannot save a product that did not load", async () => {
    const { view } = await open("/products/p1", { product: async () => null });
    expect(view.get("button[type=submit]").attributes("disabled")).toBeDefined();
  });
});
