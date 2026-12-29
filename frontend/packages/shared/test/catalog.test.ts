import { describe, expect, it, vi } from "vitest";
import { CATALOG_OPERATIONS, CATALOG_PAGE_SIZE, createCatalogClient, type GraphqlResponse } from "../src/catalog.ts";
import type { Problem, ProductInput } from "../src/types.ts";

class TestError extends Error {
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title);
    this.problem = problem;
  }
}

const setup = (response: GraphqlResponse) => {
  const send = vi.fn(async (_body: string) => response);
  const client = createCatalogClient(send, (problem) => new TestError(problem));
  const sent = (index = 0) => JSON.parse(send.mock.calls[index]![0]) as { operationName: string; query: string; variables: unknown };
  return { client, send, sent };
};

const input: ProductInput = {
  slug: "mug",
  sku: "MUG",
  name: "Mug",
  description: "A mug",
  priceAmount: 19900,
  currency: "SEK",
  categorySlugs: [],
  images: [],
  attributes: [],
};

describe("catalog client", () => {
  it("passes on which input fields were refused", async () => {
    const violations = [{ field: "input.sku", message: "must match" }];
    const { client } = setup({ errors: [{ message: "Invalid input", extensions: { violations } }] });
    const error = await client.createProduct(input).catch((failure: unknown) => failure);
    expect((error as TestError).problem).toMatchObject({ detail: "Invalid input", violations });
  });

  it("sends each call as a named operation with its query and variables", async () => {
    const { client, sent } = setup({ data: { products: [{ id: "p1" }] } });
    expect(await client.products("kitchen")).toEqual([{ id: "p1" }]);
    expect(sent()).toEqual({
      operationName: "Products",
      query: CATALOG_OPERATIONS.Products,
      variables: { categorySlug: "kitchen", first: CATALOG_PAGE_SIZE },
    });
  });

  it("asks for all products when no category is given", async () => {
    const { client, sent } = setup({ data: { products: [] } });
    await client.products();
    expect(sent().variables).toEqual({ categorySlug: null, first: CATALOG_PAGE_SIZE });
  });

  it("reads product summaries: only what a card needs, whatever the catalog sends", async () => {
    const full = {
      id: "p1",
      slug: "mug",
      sku: "MUG",
      name: "Mug",
      description: "A mug",
      stockAvailable: 3,
      price: { amount: 19900, currency: "SEK" },
      images: [
        { url: "/a.jpg", alt: "A", credit: { creator: "C", license: "CC BY", licenseUrl: "l", sourceUrl: "s" } },
        { url: "/b.jpg", alt: "B" },
      ],
      attributes: [{ name: "Material", value: "Stoneware" }],
      categories: [{ id: "c1", slug: "kitchen", name: "Kitchen" }],
    };
    const { client, sent } = setup({ data: { products: [full, { ...full, id: "p2", images: [] }] } });
    expect(await client.productSummaries("kitchen")).toEqual([
      {
        id: "p1",
        slug: "mug",
        sku: "MUG",
        name: "Mug",
        description: "A mug",
        price: { amount: 19900, currency: "SEK" },
        compareAtPrice: null,
        stockAvailable: 3,
        image: { url: "/a.jpg", alt: "A" },
      },
      expect.objectContaining({ id: "p2", image: null }),
    ]);
    expect(sent()).toMatchObject({
      operationName: "ProductSummaries",
      variables: { categorySlug: "kitchen", first: CATALOG_PAGE_SIZE },
    });
    expect(sent().query).toContain("images { url alt }");
    expect(sent().query).not.toMatch(/credit|attributes|categories/);
  });

  it("reads products by slug, by ID and the categories", async () => {
    const bySlug = setup({ data: { product: null } });
    expect(await bySlug.client.productBySlug("mug")).toBeNull();
    expect(bySlug.sent()).toMatchObject({ operationName: "Product", variables: { slug: "mug" } });

    const byId = setup({ data: { productsByIds: [{ id: "p1" }] } });
    expect(await byId.client.productForEdit("p1")).toEqual({ id: "p1" });
    expect(byId.sent()).toMatchObject({ operationName: "ProductForEdit", variables: { ids: ["p1"] } });

    const missing = setup({ data: { productsByIds: [] } });
    expect(await missing.client.productForEdit("nope")).toBeNull();

    const categories = setup({ data: { categories: [{ id: "c1", slug: "kitchen", name: "Kitchen" }] } });
    expect(await categories.client.categories()).toHaveLength(1);
    expect(categories.sent().operationName).toBe("Categories");
  });

  it("skips the call for an empty ID list", async () => {
    const { client, send } = setup({ data: {} });
    expect(await client.productsByIds([])).toEqual([]);
    expect(send).not.toHaveBeenCalled();
  });

  it("creates and updates products", async () => {
    const created = setup({ data: { createProduct: { id: "p2" } } });
    expect(await created.client.createProduct(input)).toEqual({ id: "p2" });
    expect(created.sent()).toMatchObject({ operationName: "CreateProduct", variables: { input } });

    const updated = setup({ data: { updateProduct: { id: "p1" } } });
    expect(await updated.client.updateProduct("p1", input, 4)).toEqual({ id: "p1" });
    expect(updated.sent()).toMatchObject({ operationName: "UpdateProduct", variables: { id: "p1", input, expectedVersion: 4 } });
  });

  it("turns a GraphQL error into the app's error, with the status the catalog gave", async () => {
    const { client } = setup({ errors: [{ message: "Requires admin", extensions: { status: 403 } }] });
    const error = await client.categories().catch((failure: unknown) => failure);
    expect(error).toBeInstanceOf(TestError);
    expect((error as TestError).problem).toEqual({ title: "Catalog error", status: 403, detail: "Requires admin" });
  });

  it("answers 502 for an error without a status, or a response without data", async () => {
    const noStatus = await setup({ errors: [{ message: "Boom" }] }).client.categories().catch((failure: unknown) => failure);
    expect((noStatus as TestError).problem.status).toBe(502);
    const noData = await setup({}).client.categories().catch((failure: unknown) => failure);
    expect((noData as TestError).problem).toEqual({ title: "Catalog error", status: 502, detail: undefined });
  });

  it("asks for the version only in admin operations, so the storefront works with an older catalog", () => {
    const withVersion = Object.entries(CATALOG_OPERATIONS).filter(([, query]) => /\bversion\b/.test(query)).map(([name]) => name);
    expect(withVersion).toEqual(["ProductForEdit", "CreateProduct", "UpdateProduct"]);
  });

  it.each([
    ["Products", "query"],
    ["Product", "query"],
    ["ProductsByIds", "query"],
    ["ProductForEdit", "query"],
    ["CreateProduct", "mutation"],
    ["UpdateProduct", "mutation"],
  ] as const)("%s is a named %s selecting the shared product fields", (name, kind) => {
    expect(CATALOG_OPERATIONS[name]).toContain(`${kind} ${name}(`);
    expect(CATALOG_OPERATIONS[name]).toContain("...ProductFields");
    expect(CATALOG_OPERATIONS[name]).toContain("id slug sku name description stockAvailable");
  });
});
