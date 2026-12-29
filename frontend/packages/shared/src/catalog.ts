import type { Category, EditableProduct, Problem, Product, ProductInput, ProductSummary, Violation } from "./types.ts";

/**
 * Client for catalog-service GraphQL (libs/contracts/graphql/catalog.graphqls), shared by the storefront BFF and the
 * admin app. Each app brings its own transport (URL, token, error type); the queries and response handling live here.
 */

/** Every product field the apps read. */
const PRODUCT_FIELDS = `
  fragment ProductFields on Product {
    id slug sku name description stockAvailable
    images { url alt credit { creator license licenseUrl sourceUrl } }
    price { amount currency }
    compareAtPrice { amount currency }
    attributes { name value }
    categories { id slug name }
  }`;

/** The fields a product list needs (see `ProductSummary`). */
const PRODUCT_SUMMARY_FIELDS = `
  fragment ProductSummaryFields on Product {
    id slug sku name description stockAvailable
    images { url alt }
    price { amount currency }
    compareAtPrice { amount currency }
  }`;

/** Named operations: the mock API dispatches on `operationName`, so the names are part of the contract. */
export const CATALOG_OPERATIONS = {
  Products: `query Products($categorySlug: String, $first: Int) {
    products(categorySlug: $categorySlug, first: $first) { ...ProductFields }
  } ${PRODUCT_FIELDS}`,
  ProductSummaries: `query ProductSummaries($categorySlug: String, $first: Int) {
    products(categorySlug: $categorySlug, first: $first) { ...ProductSummaryFields }
  } ${PRODUCT_SUMMARY_FIELDS}`,
  Product: `query Product($slug: String!) { product(slug: $slug) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  ProductsByIds: `query ProductsByIds($ids: [ID!]!) { productsByIds(ids: $ids) { ...ProductFields } } ${PRODUCT_FIELDS}`,
  /** Admin only, so the storefront does not depend on `version`. */
  ProductForEdit: `query ProductForEdit($ids: [ID!]!) { productsByIds(ids: $ids) { version ...ProductFields } } ${PRODUCT_FIELDS}`,
  Categories: `query Categories { categories { id slug name } }`,
  CreateProduct: `mutation CreateProduct($input: ProductInput!) { createProduct(input: $input) { version ...ProductFields } } ${PRODUCT_FIELDS}`,
  UpdateProduct: `mutation UpdateProduct($id: ID!, $input: ProductInput!, $expectedVersion: Int) {
    updateProduct(id: $id, input: $input, expectedVersion: $expectedVersion) { version ...ProductFields }
  } ${PRODUCT_FIELDS}`,
} as const;

export type CatalogOperation = keyof typeof CATALOG_OPERATIONS;

/** The whole MVP catalog fits in one page (130 products); pagination comes with search in P2. */
export const CATALOG_PAGE_SIZE = 200;

export interface GraphqlResponse {
  data?: unknown;
  errors?: { message: string; extensions?: { status?: number; violations?: Violation[] } }[];
}

/**
 * Posts one request body (JSON) to the catalog GraphQL endpoint and returns the parsed response. HTTP and network
 * failures are the transport's to throw.
 */
export type GraphqlTransport = (body: string) => Promise<GraphqlResponse>;

/**
 * A product as a list item. The catalog may send more than was asked for (the mock API ignores the selection), so the
 * summary is built field by field, which also keeps the payload to the browser small.
 */
export const toProductSummary = (product: Product | ProductSummaryFields): ProductSummary => ({
  id: product.id,
  slug: product.slug,
  sku: product.sku,
  name: product.name,
  description: product.description,
  price: product.price,
  compareAtPrice: product.compareAtPrice ?? null,
  stockAvailable: product.stockAvailable,
  image: product.images[0] ? { url: product.images[0].url, alt: product.images[0].alt } : null,
});

/** What `ProductSummaryFields` selects. */
type ProductSummaryFields = Omit<ProductSummary, "image"> & { images: { url: string; alt: string }[] };

/** Status for a GraphQL error without one: the catalog answered, but not usefully. */
const BAD_GATEWAY = 502;

export const createCatalogClient = (send: GraphqlTransport, toError: (problem: Problem) => Error) => {
  const run = async <T>(operationName: CatalogOperation, variables: Record<string, unknown> = {}): Promise<T> => {
    const body = await send(JSON.stringify({ operationName, query: CATALOG_OPERATIONS[operationName], variables }));
    const [error] = body.errors ?? [];
    if (error || !body.data) {
      const status = error?.extensions?.status ?? BAD_GATEWAY;
      throw toError({ title: "Catalog error", status, detail: error?.message, violations: error?.extensions?.violations });
    }
    return body.data as T;
  };

  const productsByIds = async (ids: string[]): Promise<Product[]> =>
    ids.length === 0 ? [] : (await run<{ productsByIds: Product[] }>("ProductsByIds", { ids })).productsByIds;

  return {
    products: async (categorySlug?: string): Promise<Product[]> =>
      (await run<{ products: Product[] }>("Products", { categorySlug: categorySlug ?? null, first: CATALOG_PAGE_SIZE }))
        .products,
    productSummaries: async (categorySlug?: string): Promise<ProductSummary[]> =>
      (
        await run<{ products: ProductSummaryFields[] }>("ProductSummaries", {
          categorySlug: categorySlug ?? null,
          first: CATALOG_PAGE_SIZE,
        })
      ).products.map(toProductSummary),
    productBySlug: async (slug: string): Promise<Product | null> =>
      (await run<{ product: Product | null }>("Product", { slug })).product,
    productsByIds,
    productForEdit: async (id: string): Promise<EditableProduct | null> =>
      (await run<{ productsByIds: EditableProduct[] }>("ProductForEdit", { ids: [id] })).productsByIds[0] ?? null,
    categories: async (): Promise<Category[]> => (await run<{ categories: Category[] }>("Categories")).categories,
    createProduct: async (input: ProductInput): Promise<EditableProduct> =>
      (await run<{ createProduct: EditableProduct }>("CreateProduct", { input })).createProduct,
    /** Refused if the product was edited since `expectedVersion`, the version the form was loaded with. */
    updateProduct: async (id: string, input: ProductInput, expectedVersion: number): Promise<EditableProduct> =>
      (await run<{ updateProduct: EditableProduct }>("UpdateProduct", { id, input, expectedVersion })).updateProduct,
  };
};

export type CatalogClient = ReturnType<typeof createCatalogClient>;
