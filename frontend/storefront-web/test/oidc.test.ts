import { describe, expect, it, vi } from "vitest";
import {
  buildAuthorizeUrl,
  buildLogoutUrl,
  exchangeCode,
  refreshTokenSet,
  rolesFromClaims,
  userFromClaims,
  validateIdTokenClaims,
  type Discovery,
  type OidcClientConfig,
} from "../server/lib/oidc";
import { codeChallengeFor, createPkcePair } from "../server/lib/pkce";

const discovery: Discovery = {
  issuer: "https://idp.test",
  authorization_endpoint: "https://idp.test/authorize",
  token_endpoint: "https://idp.test/token",
  end_session_endpoint: "https://idp.test/logout",
};
const config: OidcClientConfig = {
  issuer: "https://idp.test",
  clientId: "storefront-web",
  clientSecret: "test-secret",
  scope: "openid email",
  redirectUri: "http://localhost:3000/auth/callback",
};

const jsonResponse = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

describe("pkce", () => {
  it("derives the RFC 7636 S256 challenge", () => {
    // Test vector from RFC 7636 appendix B.
    expect(codeChallengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")).toBe(
      "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
    );
  });

  it("creates a fresh verifier each time", () => {
    expect(createPkcePair().verifier).not.toBe(createPkcePair().verifier);
  });
});

describe("oidc client", () => {
  it("builds an authorize URL with PKCE, state and nonce", () => {
    const url = new URL(buildAuthorizeUrl(discovery, config, { state: "s", nonce: "n", codeChallenge: "c" }));
    expect(url.origin + url.pathname).toBe("https://idp.test/authorize");
    expect(Object.fromEntries(url.searchParams)).toMatchObject({
      response_type: "code",
      client_id: "storefront-web",
      redirect_uri: config.redirectUri,
      state: "s",
      nonce: "n",
      code_challenge: "c",
      code_challenge_method: "S256",
    });
  });

  it("exchanges a code for tokens and computes the expiry", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ access_token: "at", refresh_token: "rt", id_token: "it", expires_in: 60 }));
    const tokens = await exchangeCode(discovery, config, "code-1", "verifier-1", fetchMock, 1_000);
    expect(tokens).toEqual({ accessToken: "at", refreshToken: "rt", idToken: "it", expiresAt: 61_000 });
    const body = (fetchMock.mock.calls[0] as unknown as [string, RequestInit])[1].body as URLSearchParams;
    expect(body.get("grant_type")).toBe("authorization_code");
    expect(body.get("code_verifier")).toBe("verifier-1");
    expect(body.get("client_secret")).toBe("test-secret");
  });

  it("keeps the old refresh token when the provider does not rotate it", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ access_token: "at2", expires_in: 60 }));
    const tokens = await refreshTokenSet(discovery, config, "rt-old", fetchMock, 0);
    expect(tokens.refreshToken).toBe("rt-old");
  });

  it("fails when the token endpoint rejects the request", async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ error: "invalid_grant" }, 400));
    await expect(exchangeCode(discovery, config, "bad", "v", fetchMock)).rejects.toThrow(/400/);
  });

  it("builds a logout URL with the ID token hint", () => {
    const url = new URL(buildLogoutUrl(discovery, "id-token", "http://localhost:3000/")!);
    expect(url.searchParams.get("id_token_hint")).toBe("id-token");
    expect(buildLogoutUrl({ ...discovery, end_session_endpoint: undefined }, undefined, "/")).toBeNull();
  });
});

describe("id token claims", () => {
  const valid = { iss: "https://idp.test", aud: "storefront-web", nonce: "n1", exp: 2_000, sub: "u1" };
  const expected = { issuer: "https://idp.test", clientId: "storefront-web", nonce: "n1" };

  it("accepts matching claims", () => {
    expect(() => validateIdTokenClaims(valid, expected, 1_000_000)).not.toThrow();
  });

  it.each([
    ["issuer", { iss: "https://evil.test" }],
    ["audience", { aud: "other-client" }],
    ["nonce", { nonce: "replayed" }],
    ["expired", { exp: 999 }],
  ])("rejects a wrong %s", (_name, override) => {
    expect(() => validateIdTokenClaims({ ...valid, ...override }, expected, 1_000_000)).toThrow();
  });

  it("reads roles from Entra and Keycloak claims and ignores unknown roles", () => {
    expect(rolesFromClaims({ roles: ["admin", "superuser"] })).toEqual(["admin"]);
    expect(rolesFromClaims({ realm_access: { roles: ["customer", "offline_access"] } })).toEqual(["customer"]);
    expect(rolesFromClaims({})).toEqual([]);
  });

  it("maps claims to a session user", () => {
    expect(userFromClaims({ sub: "u1", email: "a@b.test", preferred_username: "anna", roles: ["customer"] })).toEqual({
      sub: "u1",
      email: "a@b.test",
      name: "anna",
      roles: ["customer"],
    });
  });
});
