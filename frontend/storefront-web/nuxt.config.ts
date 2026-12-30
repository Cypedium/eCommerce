// https://nuxt.com/docs/api/configuration/nuxt-config
export default defineNuxtConfig({
  compatibilityDate: "2026-12-01",
  devtools: { enabled: false },
  css: ["~/assets/css/main.css"],
  build: { transpile: ["@shop/shared"] },

  app: {
    head: {
      htmlAttrs: { lang: "en" },
      titleTemplate: "%s · Aurell Goods",
      meta: [{ name: "viewport", content: "width=device-width, initial-scale=1" }],
      link: [{ rel: "icon", type: "image/svg+xml", href: "/favicon.svg" }],
    },
  },

  // Every value can be overridden at runtime with NUXT_* environment variables, so one image runs
  // in every environment. Secrets have no default and must come from .env / Key Vault.
  runtimeConfig: {
    apiBaseUrl: "http://localhost:4000", // NUXT_API_BASE_URL (APIM)
    catalogGraphqlUrl: "http://localhost:4000/catalog/graphql", // NUXT_CATALOG_GRAPHQL_URL
    oidcIssuer: "http://localhost:4000/oidc", // NUXT_OIDC_ISSUER
    oidcClientId: "storefront-web", // NUXT_OIDC_CLIENT_ID
    oidcClientSecret: "", // NUXT_OIDC_CLIENT_SECRET
    oidcScope: "openid profile email offline_access", // NUXT_OIDC_SCOPE
    sessionPassword: "", // NUXT_SESSION_PASSWORD, at least 32 characters
    sessionCookieSecure: true, // NUXT_SESSION_COOKIE_SECURE=false only for plain-http localhost
    adminWebUrl: "http://localhost:5174", // NUXT_ADMIN_WEB_URL: staff land here after sign-in (/orders or /warehouse)
    public: {
      siteUrl: "http://localhost:3000", // NUXT_PUBLIC_SITE_URL
    },
  },

  routeRules: {
    "/cart": { ssr: false },
    "/checkout/**": { ssr: false },
  },

  // Catalog pages are the same for every visitor: in production, cache the rendered HTML briefly
  // (stale-while-revalidate). Anything per-user (account menu, cart count) renders client-side only, so it never
  // lands in this cache. Not in dev: a cached page sends its data as a separately cached /_payload.json, and the dev
  // server keeps both on disk across restarts, so HTML and data from different code or moments could meet and break
  // hydration. Dev renders every page fresh, with its data inline.
  $production: {
    routeRules: {
      "/": { swr: 60 },
      "/categories/**": { swr: 60 },
      "/products/**": { swr: 60 },
      "/photo-credits": { swr: 3600 },
    },
  },

  nitro: {
    storage: {
      sessions: { driver: "memory" },
    },
  },

  typescript: { strict: true },
});
