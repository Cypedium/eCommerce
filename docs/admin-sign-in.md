# Admin sign-in with Keycloak

How admins and warehouse staff sign in to `admin-web`, work and sign out. Locally, Keycloak is the identity provider (realm `shop`) and the nginx gateway stands in for APIM in front of the services (or the mock API stands in for both, for frontend-only work). In Azure, Entra External ID and APIM take those roles; the flow is the same.

Unlike the storefront, admin-web has no server of its own. It is a Vue single-page app and a **public client**: the browser talks to Keycloak directly with Authorization Code + PKCE through `oidc-client-ts`, with no client secret. Tokens are kept **in memory only**, never in `localStorage`. See the [storefront sign-in](storefront-sign-in.md) for the server-side variant.

## Steps

1. The app loads `/config.json` to find Keycloak and the API. Locally, the dev server serves the git-ignored `config.local.json` instead.
2. The user opens a page that needs a role (for example `/orders`). The router guard finds no signed-in user and starts sign-in, remembering the page as `returnTo`.
3. `oidc-client-ts` creates a PKCE verifier and `state` and redirects the browser to Keycloak.
4. The user signs in at Keycloak, which redirects back to `/callback` with a one-time `code`.
5. The callback page swaps the `code` and the PKCE verifier for tokens. It calls Keycloak's token endpoint cross-origin, which works because Keycloak allows `http://localhost:5174` (CORS). It also checks the ID token.
6. The app reads the roles from the ID token and goes to `returnTo`, but only if it is a same-site path. From `/`, admins land on the orders page and warehouse staff on the pick queue. A page that needs another role shows "No access".
7. Every API call carries the access token. The API checks the signature, issuer, `shop-api` audience, expiry and role. A warehouse user calling an admin endpoint gets 403.
8. Shortly before the access token expires, `oidc-client-ts` renews it with the refresh token.
9. A page reload clears the in-memory tokens. The next protected page starts sign-in again, and Keycloak's own session cookie signs the user straight back in without the login form.
10. **Sign out** drops the tokens and ends the Keycloak session. Warehouse staff then return to the storefront (`storefrontUrl` in config.json), where they signed in; admins return to admin-web.

## Chart

```mermaid
sequenceDiagram
    autonumber
    actor Staff as Admin or warehouse user
    participant App as admin-web<br/>(Vue SPA in the browser)
    participant KC as Keycloak<br/>(realm shop)
    participant API as Services via gateway<br/>(or mock API; APIM in Azure)

    Note over Staff,API: Start-up
    Staff->>App: Open http://localhost:5174/orders
    App->>App: GET /config.json<br/>(locally config.local.json)
    App->>App: Tokens in memory only, no user yet

    Note over Staff,API: Sign in: Authorization Code + PKCE, public client
    App->>App: Router guard: /orders needs role admin<br/>and nobody is signed in
    App->>App: oidc-client-ts creates PKCE verifier and state<br/>(state holds returnTo /orders)
    App-->>Staff: Redirect to Keycloak /auth<br/>(client admin-web, code_challenge S256)
    Staff->>KC: Username and password
    KC-->>App: Redirect to /callback?code and state
    App->>KC: POST /token, cross-origin (CORS allows :5174)<br/>code and code_verifier, no client secret
    KC-->>App: Access, refresh and ID tokens
    App->>App: Check the ID token and read roles<br/>Keep tokens in memory
    alt returnTo is a same-site path and the role matches
        App-->>Staff: Show /orders
    else Role does not match
        App-->>Staff: Show No access
    end

    Note over Staff,API: Work
    Staff->>App: Mark a pick job packed, edit a product, ...
    App->>API: REST or GraphQL with Bearer access token
    API->>API: Check RS256 signature (Keycloak JWKS),<br/>issuer, aud shop-api, expiry, role
    alt Role allowed
        API-->>App: 200 with data
    else Wrong role, e.g. warehouse on /v1/admin/orders
        API-->>App: 403 problem details
    end
    opt Access token about to expire
        App->>KC: POST /token (refresh_token)
        KC-->>App: New tokens
    end

    Note over Staff,API: Page reload
    Staff->>App: Reload the page
    App->>App: In-memory tokens are gone
    App-->>Staff: Redirect to Keycloak /auth
    KC-->>App: Keycloak session still alive:<br/>straight back to /callback, no login form

    Note over Staff,API: Sign out
    Staff->>App: Click "Sign out"
    App->>App: Remove the user and tokens
    App-->>Staff: Redirect to Keycloak /logout (id_token_hint)
    KC-->>Staff: Session ended, back to http://localhost:5174/
```

## Roles

| Role | Lands on | Can use |
| --- | --- | --- |
| `admin` | Orders | Orders, products, stock |
| `warehouse` | Pick queue | Pick queue only |
| `customer` | No access | Nothing in admin-web (the API answers 403) |

The app only hides what a role cannot use. The API enforces every role itself (CLAUDE.md §7). The two can differ: the mock API lets admins list pick jobs, but the app shows the pick queue to `warehouse` only.

## Where it lives

| Step | Code |
| --- | --- |
| Runtime config and local override | [`src/config.ts`](../frontend/admin-web/src/config.ts), [`vite.config.ts`](../frontend/admin-web/vite.config.ts) |
| `oidc-client-ts` settings (PKCE, in-memory tokens, silent renew) | [`src/auth/auth.ts`](../frontend/admin-web/src/auth/auth.ts) |
| Sign-in, callback, sign-out | [`src/stores/auth.ts`](../frontend/admin-web/src/stores/auth.ts), [`src/views/CallbackView.vue`](../frontend/admin-web/src/views/CallbackView.vue) |
| Route guard and role-based landing page | [`src/router/index.ts`](../frontend/admin-web/src/router/index.ts), [`src/auth/roles.ts`](../frontend/admin-web/src/auth/roles.ts) |
| Bearer token on API calls | [`src/services/http.ts`](../frontend/admin-web/src/services/http.ts) |
| Token check in the mock API | [`src/external-issuer.ts`](../frontend/mock-api/src/external-issuer.ts) |
| Keycloak client `admin-web` | [`local/keycloak/shop-realm.json`](../local/keycloak/shop-realm.json) |
