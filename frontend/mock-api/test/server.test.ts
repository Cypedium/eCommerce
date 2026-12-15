import { createHash, randomBytes } from "node:crypto";
import { mkdtempSync, rmSync } from "node:fs";
import type { AddressInfo } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { createMockApi } from "../src/server.ts";

const JPEG_BYTES = Buffer.from("ffd8ffe000104a464946", "hex");

let baseUrl = "";
let api: ReturnType<typeof createMockApi>;
let imageCacheDir = "";
let photoDownloads = 0;
let photosOnline = true;

beforeAll(async () => {
  imageCacheDir = mkdtempSync(join(tmpdir(), "mock-api-images-"));
  api = createMockApi({
    publicUrl: "http://localhost:0",
    allowedOrigins: [],
    imageCacheDir,
    fetchImage: async () => {
      photoDownloads += 1;
      if (!photosOnline) throw new Error("offline");
      return JPEG_BYTES;
    },
  });
  await new Promise<void>((resolve) => api.server.listen(0, "127.0.0.1", resolve));
  baseUrl = `http://127.0.0.1:${(api.server.address() as AddressInfo).port}`;
});

afterAll(async () => {
  await new Promise<void>((resolve) => api.server.close(() => resolve()));
  rmSync(imageCacheDir, { recursive: true, force: true });
});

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

describe("product photos", () => {
  it("downloads a photo once, then serves it from the cache", async () => {
    photosOnline = true;
    const before = photoDownloads;
    const first = await fetch(`${baseUrl}/images/cast-iron-pan-28.jpg`);
    expect(first.headers.get("content-type")).toBe("image/jpeg");
    expect(Buffer.from(await first.arrayBuffer())).toEqual(JPEG_BYTES);
    await fetch(`${baseUrl}/images/cast-iron-pan-28.jpg`);
    expect(photoDownloads - before).toBe(1);
  });

  it("falls back to the drawn placeholder when the photo cannot be downloaded", async () => {
    photosOnline = false;
    const response = await fetch(`${baseUrl}/images/enamel-mug.jpg`);
    expect(response.status).toBe(200);
    expect(response.headers.get("content-type")).toBe("image/svg+xml");
  });

  it("sends the photo credit with the product", async () => {
    const product = api.store.getProductBySlug("cast-iron-pan-28");
    expect(product?.images[0]?.url).toMatch(/\/images\/cast-iron-pan-28\.jpg$/);
    expect(product?.images[0]?.credit).toMatchObject({ creator: expect.any(String), license: expect.any(String) });
  });
});
