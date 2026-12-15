import { createHash, randomBytes } from "node:crypto";
import type { AddressInfo } from "node:net";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { createMockApi } from "../src/server.ts";

let baseUrl = "";
let api: ReturnType<typeof createMockApi>;

beforeAll(async () => {
  api = createMockApi({ publicUrl: "http://localhost:0", allowedOrigins: [] });
  await new Promise<void>((resolve) => api.server.listen(0, "127.0.0.1", resolve));
  baseUrl = `http://127.0.0.1:${(api.server.address() as AddressInfo).port}`;
});

afterAll(() => new Promise<void>((resolve) => api.server.close(() => resolve())));

/** Runs the authorization code + PKCE flow against the mock IdP and returns an access token. */
const signIn = async (sub: string): Promise<string> => {
  const verifier = randomBytes(32).toString("base64url");
  const params = new URLSearchParams({
    response_type: "code",
    client_id: "admin-web",
    redirect_uri: "http://localhost:5174/callback",
    code_challenge: createHash("sha256").update(verifier).digest("base64url"),
    code_challenge_method: "S256",
    scope: "openid",
    state: "s1",
    sub,
  });
  const authorize = await fetch(`${baseUrl}/oidc/authorize`, { method: "POST", body: params, redirect: "manual" });
  const code = new URL(authorize.headers.get("location")!).searchParams.get("code")!;
  const token = await fetch(`${baseUrl}/oidc/token`, {
    method: "POST",
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code,
      client_id: "admin-web",
      redirect_uri: "http://localhost:5174/callback",
      code_verifier: verifier,
    }),
  });
  return ((await token.json()) as { access_token: string }).access_token;
};

describe("mock api auth", () => {
  it("returns 401 without a token", async () => {
    const response = await fetch(`${baseUrl}/v1/cart`);
    expect(response.status).toBe(401);
    expect(response.headers.get("content-type")).toContain("application/problem+json");
  });

  it("returns 403 for a customer token on an admin endpoint", async () => {
    const token = await signIn("cust-anna");
    const response = await fetch(`${baseUrl}/v1/admin/orders`, { headers: { authorization: `Bearer ${token}` } });
    expect(response.status).toBe(403);
  });

  it("lets an admin list orders", async () => {
    const token = await signIn("staff-admin");
    const response = await fetch(`${baseUrl}/v1/admin/orders`, { headers: { authorization: `Bearer ${token}` } });
    expect(response.status).toBe(200);
  });

  it("rejects a token exchange with the wrong PKCE verifier", async () => {
    const params = new URLSearchParams({
      response_type: "code",
      client_id: "admin-web",
      redirect_uri: "http://localhost:5174/callback",
      code_challenge: createHash("sha256").update("right").digest("base64url"),
      code_challenge_method: "S256",
      sub: "staff-admin",
    });
    const authorize = await fetch(`${baseUrl}/oidc/authorize`, { method: "POST", body: params, redirect: "manual" });
    const code = new URL(authorize.headers.get("location")!).searchParams.get("code")!;
    const token = await fetch(`${baseUrl}/oidc/token`, {
      method: "POST",
      body: new URLSearchParams({
        grant_type: "authorization_code",
        code,
        client_id: "admin-web",
        redirect_uri: "http://localhost:5174/callback",
        code_verifier: "wrong",
      }),
    });
    expect(token.status).toBe(400);
  });

  it("serves the catalog over GraphQL to a client-credentials token", async () => {
    const token = await fetch(`${baseUrl}/oidc/token`, {
      method: "POST",
      body: new URLSearchParams({ grant_type: "client_credentials", client_id: "storefront-web", client_secret: "x" }),
    });
    const { access_token: accessToken } = (await token.json()) as { access_token: string };
    const response = await fetch(`${baseUrl}/catalog/graphql`, {
      method: "POST",
      headers: { authorization: `Bearer ${accessToken}`, "content-type": "application/json" },
      body: JSON.stringify({ operationName: "Products", query: "query Products { products { id } }", variables: {} }),
    });
    const body = (await response.json()) as { data: { products: unknown[] } };
    expect(body.data.products.length).toBeGreaterThan(0);
  });
});
