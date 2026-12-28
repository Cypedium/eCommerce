// @vitest-environment happy-dom
import type { Product } from "@shop/shared";
import { flushPromises, mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { API_KEY, type Api, type StockLevel } from "../src/services/api";
import { ApiError } from "../src/services/http";
import ProductEditView from "../src/views/ProductEditView.vue";

const product: Product = {
  id: "p1",
  slug: "wool-blanket",
  sku: "HOM-BLK",
  name: "Wool blanket",
  description: "Warm.",
  images: [],
  price: { amount: 129950, currency: "SEK" },
  attributes: [],
  categories: [],
  stockAvailable: 3,
};
const level = (onHand: number, reserved = 0): StockLevel => ({ productId: "p1", onHand, reserved, available: onHand - reserved });

const open = async (stock: { get: ReturnType<typeof vi.fn>; set: ReturnType<typeof vi.fn> }) => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/products", component: { template: "<div />" } },
      { path: "/products/:id", name: "product-edit", component: ProductEditView },
    ],
  });
  await router.push("/products/p1");
  const api = { catalog: { categories: async () => [], product: async () => product }, stock } as unknown as Api;
  const view = mount(ProductEditView, { global: { plugins: [router], provide: { [API_KEY as symbol]: api } } });
  await flushPromises();
  const form = view.findAll("form")[1]!;
  const save = async (units: number) => {
    await form.get("#onHand").setValue(units);
    await form.trigger("submit");
    await flushPromises();
  };
  return { form, save };
};

describe("stock form", () => {
  it("shows on hand, reserved and available", async () => {
    const { form } = await open({ get: vi.fn(async () => level(5, 2)), set: vi.fn() });
    expect(form.findAll("strong").map((value) => value.text())).toEqual(["5", "2", "3"]);
  });

  it("saves against the level it shows", async () => {
    const set = vi.fn(async () => level(8, 2));
    const { form, save } = await open({ get: vi.fn(async () => level(5, 2)), set });
    await save(8);
    expect(set).toHaveBeenCalledWith("p1", 8, 5);
    expect(form.text()).toContain("Stock saved: 6 available to sell.");
  });

  it("explains a refused save and shows the new level", async () => {
    const get = vi.fn().mockResolvedValueOnce(level(5)).mockResolvedValueOnce(level(4));
    const set = vi.fn().mockRejectedValueOnce(new ApiError({ title: "Conflict", status: 409, detail: "Count again" })).mockResolvedValueOnce(level(6));
    const { form, save } = await open({ get, set });
    await save(6);
    expect(form.get("#onHand-error").text()).toBe("Count again");
    expect(form.findAll("strong")[0]!.text()).toBe("4");
    await save(6);
    expect(set).toHaveBeenLastCalledWith("p1", 6, 4);
  });

  it("does not save before the level is known", async () => {
    const get = vi.fn().mockRejectedValueOnce(new ApiError({ title: "Down", status: 503 })).mockResolvedValueOnce(level(5));
    const set = vi.fn(async () => level(6));
    const { form, save } = await open({ get, set });
    expect(form.get("[role=alert]").text()).toContain("Could not load the current stock");
    await save(6);
    expect(set).not.toHaveBeenCalled();
    await form.get(".link-button").trigger("click");
    await flushPromises();
    await save(6);
    expect(set).toHaveBeenCalledWith("p1", 6, 5);
  });
});
