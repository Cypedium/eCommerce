# mock-api (local development only)

A single Node process that stands in for everything the frontends talk to, so they run before the Java services exist:

- **APIM + services:** the REST and GraphQL contracts in `libs/contracts`, backed by in-memory data. It follows the real saga: stock is reserved at checkout, the payment outcome comes from the Klarna test page, a pick job is created on capture, and packing triggers a PostNord-style label and "Shipped" about 3 s later. Orders left unpaid for 15 minutes are cancelled and their stock released.
- **Identity provider:** OIDC discovery, Authorization Code + PKCE, refresh tokens and client credentials, with a page to pick a test user. Tokens are HS256 JWTs signed with a key generated at start-up, so they stop working when the process restarts.
- **Klarna test page:** `/klarna-test/pay`, with Approve and Decline.

It checks roles like the real services do (401 with no token, 403 for the wrong role, customers see only their own orders). It is not a substitute for contract tests against the real services, and it is never deployed.

```bash
pnpm dev:mock-api          # from the repo root; http://localhost:4000
```

| Variable | Default |
| --- | --- |
| `MOCK_API_PORT` | `4000` |
| `MOCK_API_PUBLIC_URL` | `http://localhost:4000` |
| `MOCK_API_ALLOWED_ORIGINS` | `http://localhost:3000,http://localhost:5174` |

The GraphQL endpoint dispatches on `operationName` and does not parse queries. Use the operation names the apps send.
