# Storefront sign-in with Keycloak

How a shopper signs in to the storefront, shops and signs out. Locally, Keycloak is the identity provider (realm `shop`) and the nginx gateway stands in for APIM in front of the services (or the mock API stands in for both, for frontend-only work). In Azure, Entra External ID and APIM take those roles; the flow is the same.

The Nuxt server acts as a BFF (backend for frontend). Tokens stay on the server. The browser only gets an HttpOnly session cookie (`shop_session`) holding a session ID.

## Steps

1. The shopper clicks **Sign in**. The BFF creates a PKCE verifier, a `state` and a `nonce`, stores them in the server-side session and redirects the browser to Keycloak.
2. The shopper signs in at Keycloak, which redirects back to `/auth/callback` with a one-time `code`.
3. The BFF checks `state`, then swaps the `code`, the PKCE verifier and its client secret for tokens. It checks the ID token's issuer, audience, `nonce` and expiry.
4. The BFF gives the session a new ID (against session fixation), moves the guest cart into the shopper's cart and redirects to the page the shopper came from. Staff without the `customer` role go to admin-web instead (`NUXT_ADMIN_WEB_URL`): admins to `/orders`, warehouse staff to the pick queue at `/warehouse`. There, Keycloak's session signs them in without the login form. The shop keeps no session for them, so once they sign out in admin-web (which sends warehouse staff back here) the shop is signed out too and the next person can sign in. This needs the storefront to sign in without `offline_access` against Keycloak (`NUXT_OIDC_SCOPE=openid profile email`): with it, Keycloak keeps only an offline session and admin-web shows the login form again.
5. For each API call, the browser sends only the cookie. The BFF adds the shopper's access token, and refreshes it first when less than 30 s remain.
6. The API (the Spring services, or the mock API) checks the token: RS256 signature against Keycloak's keys, issuer, `shop-api` audience, expiry and role.
7. Signed-out visitors still see the catalog: the BFF calls the API with its own client-credentials token (scope `catalog.read`).
8. **Sign out** deletes the server-side session and the cookie, then ends the Keycloak session.

## Chart

```mermaid
sequenceDiagram
    autonumber
    actor Shopper
    participant Browser
    participant BFF as Storefront BFF<br/>(Nuxt server)
    participant KC as Keycloak<br/>(realm shop)
    participant API as Services via gateway<br/>(or mock API; APIM in Azure)

    Note over Shopper,API: Sign in: Authorization Code + PKCE
    Shopper->>Browser: Click "Sign in"
    Browser->>BFF: GET /auth/login?returnTo=/orders
    BFF->>BFF: Create PKCE verifier, state, nonce<br/>and keep them in the session
    BFF-->>Browser: 302 to Keycloak /auth<br/>(code_challenge S256, state, nonce)
    Browser->>KC: Open the login page
    Shopper->>KC: Username and password
    KC-->>Browser: 302 to /auth/callback?code and state
    Browser->>BFF: GET /auth/callback?code and state
    BFF->>BFF: Check state and login age
    BFF->>KC: POST /token<br/>(code, code_verifier, client secret)
    KC-->>BFF: Access, refresh and ID tokens
    BFF->>BFF: Check ID token: issuer, audience, nonce, expiry
    BFF->>BFF: New session ID (session fixation)<br/>Tokens stay on the server
    opt Guest cart has items
        BFF->>API: POST /v1/cart/items (Bearer access token)
    end
    BFF-->>Browser: 302 to /orders<br/>Set-Cookie shop_session (HttpOnly, SameSite=Lax)

    Note over Shopper,API: Shop while signed in
    Browser->>BFF: POST /api/cart/items (cookie only)
    opt Access token expires within 30 s
        BFF->>KC: POST /token (refresh_token), once for parallel requests
        KC-->>BFF: New access token
    end
    BFF->>API: POST /v1/cart/items (Bearer access token)
    API->>API: Check RS256 signature (Keycloak JWKS),<br/>issuer, aud shop-api, expiry, role customer
    API-->>BFF: Cart
    BFF-->>Browser: Cart

    Note over Shopper,API: Catalog (every visitor, signed in or not)
    Browser->>BFF: GET /api/catalog/products
    alt In the BFF's catalog cache (30 s)
        BFF-->>Browser: Products
    else Not cached
        BFF->>KC: POST /token (client_credentials, scope catalog.read)
        KC-->>BFF: Service access token (cached until it expires)
        BFF->>API: GraphQL products (Bearer service token)
        API-->>BFF: Products
        BFF-->>Browser: Products
    end

    Note over Shopper,API: Sign out
    Shopper->>Browser: Click "Sign out"
    Browser->>BFF: POST /auth/logout
    BFF->>BFF: Delete the session and the cookie
    BFF-->>Browser: 303 to Keycloak /logout (id_token_hint)
    Browser->>KC: End the Keycloak session
    KC-->>Browser: 302 to the storefront home page
```

## Where it lives

| Step | Code |
| --- | --- |
| Sign-in start | [`server/routes/auth/login.get.ts`](../frontend/storefront-web/server/routes/auth/login.get.ts) |
| Callback, token exchange, session rotation | [`server/routes/auth/callback.get.ts`](../frontend/storefront-web/server/routes/auth/callback.get.ts) |
| Token refresh, service token, 401 handling | [`server/utils/auth.ts`](../frontend/storefront-web/server/utils/auth.ts) |
| Session cookie and server-side store | [`server/utils/session.ts`](../frontend/storefront-web/server/utils/session.ts) |
| Sign out | [`server/routes/auth/logout.post.ts`](../frontend/storefront-web/server/routes/auth/logout.post.ts) |
| Token check in the mock API | [`src/external-issuer.ts`](../frontend/mock-api/src/external-issuer.ts) |
| Keycloak realm, clients and test users | [`local/keycloak/shop-realm.json`](../local/keycloak/shop-realm.json) |
