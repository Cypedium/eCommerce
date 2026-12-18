# ADR 0009: Cursor paging for backend lists

- Status: Accepted
- Date: 2026-12-18

## Context

Every backend list stops at a fixed cap and hides the rest:

- catalog `products`: 50 by default, at most 200;
- order-service `GET /v1/orders` and `GET /v1/admin/orders`: newest 200;
- fulfillment-service `GET /v1/pick-jobs`: oldest 200 open jobs.

The MVP catalog (130 products) fits under the cap, but a growing catalog would lose products from the storefront without any error. Contract changes must be backward compatible (CLAUDE.md §5), so the existing `products` field and the REST array bodies cannot change shape.

## Decisions

1. **Cursor paging, not page numbers.**
   - The next page is asked for with an opaque cursor that names the last item of the previous page.
   - The query continues from that item with a keyset condition on the list's unique sort order. For products that order is `(created_at, id)`, which an index already covers.
   - The service reads one item more than asked for to set `hasNextPage`. There is no total count.
2. **The catalog gets a new GraphQL field, `productPage(categorySlug, first, after)`.**
   - It returns a Relay-style connection: `edges { cursor node }` and `pageInfo { hasNextPage endCursor }`.
   - `products` stays as it is, so existing clients are unaffected.
   - `first` is 1 to 200 (default 50). Outside that range, or with a cursor that does not decode, the answer is a `BAD_REQUEST` error that does not repeat the input.
3. **Cursor format.** base64url of `1|<createdAt>|<id>`. The leading version lets the format change later while old cursors are still rejected cleanly. Clients must treat the cursor as opaque.
4. **REST lists, when they get paging, keep their array body.** The next page goes in a `Link: <…?cursor=…>; rel="next"` header (RFC 8288), so `/v1` clients keep working. This applies to the order and pick-job lists when they are paged; they are not changed yet.

Rejected:

- **Page number and size.** Rows shift when items are added between requests, so a shopper can see a product twice or miss one. Deep pages get slower, and a total count costs an extra query.
- **Changing `products` to a connection.** It breaks the storefront, order-service, fulfillment-service and the mock API at once.
- **A `/v2` with `{ items, nextCursor }` bodies for REST.** Two versions to keep in services, contracts and APIM for no gain over a header.

## Consequences

- A client can walk the whole catalog in pages of up to 200 without gaps or repeats, also while products are being added.
- There is no "page 5 of 12" and no jumping to a page. The UI pattern is "Load more" or infinite scroll.
- A sort order used for paging must end in a unique column (here `id`) and have an index.
- The frontends still use `products`. Moving the storefront and admin to `productPage`, and paging the REST lists, are separate changes.
