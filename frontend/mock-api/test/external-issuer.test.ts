import { generateKeyPairSync, sign, type KeyObject } from "node:crypto";
import { beforeAll, describe, expect, it, vi } from "vitest";
import { createExternalIssuer, peekIssuer } from "../src/external-issuer.ts";
import { ProblemError } from "../src/problem.ts";

const ISSUER = "http://keycloak.test/realms/shop";
const now = () => Math.floor(Date.now() / 1000);

const keyPair = (kid: string) => {
  const { publicKey, privateKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  return { kid, privateKey, jwk: { ...publicKey.export({ format: "jwk" }), kid, use: "sig", alg: "RS256" } };
};

const signJwt = (claims: Record<string, unknown>, privateKey: KeyObject, kid: string, alg = "RS256") => {
  const part = (value: unknown) => Buffer.from(JSON.stringify(value)).toString("base64url");
  const data = `${part({ alg, kid, typ: "JWT" })}.${part(claims)}`;
  return `${data}.${sign("RSA-SHA256", Buffer.from(data), privateKey).toString("base64url")}`;
};

const claims = (extra: Record<string, unknown> = {}) => ({
  iss: ISSUER,
  aud: ["shop-api", "account"],
  sub: "8d4f-anna",
  azp: "storefront-web",
  exp: now() + 300,
  iat: now(),
  scope: "openid email profile",
  email: "anna@example.test",
  name: "Anna Andersson",
  roles: ["customer", "offline_access"],
  ...extra,
});

let current = keyPair("key-1");
const fetchMock = vi.fn(async (url: string | URL | Request) =>
  Response.json(
    String(url).endsWith("/.well-known/openid-configuration")
      ? { issuer: ISSUER, jwks_uri: `${ISSUER}/protocol/openid-connect/certs` }
      : { keys: [current.jwk, { kty: "EC", kid: "ignored", crv: "P-256", x: "x", y: "y" }] },
  ),
);
const issuer = createExternalIssuer(ISSUER, fetchMock);

const rejection = (token: string): string => {
  try {
    issuer.verify(token);
  } catch (error) {
    if (error instanceof ProblemError && error.status === 401) return error.message;
    throw error;
  }
  return "accepted";
};

beforeAll(() => issuer.refreshKeys());

describe("external issuer (local Keycloak)", () => {
  it("accepts a valid RS256 token and maps it to the mock's claims", () => {
    expect(issuer.verify(signJwt(claims(), current.privateKey, "key-1"))).toEqual({
      iss: ISSUER,
      sub: "8d4f-anna",
      aud: "shop-api",
      exp: expect.any(Number),
      iat: expect.any(Number),
      azp: "storefront-web",
      scope: "openid email profile",
      roles: ["customer"],
      email: "anna@example.test",
      name: "Anna Andersson",
    });
  });

  it("rejects a forged signature", () => {
    const other = keyPair("key-1");
    expect(rejection(signJwt(claims(), other.privateKey, "key-1"))).not.toBe("accepted");
  });

  it.each([
    ["another issuer", { iss: "http://evil.test" }],
    ["a token for another API", { aud: "account" }],
    ["an expired token", { exp: now() - 1 }],
  ])("rejects %s", (_name, extra) => {
    expect(rejection(signJwt(claims(extra), current.privateKey, "key-1"))).not.toBe("accepted");
  });

  it("rejects other algorithms and malformed tokens", () => {
    expect(rejection(signJwt(claims(), current.privateKey, "key-1", "HS256"))).not.toBe("accepted");
    expect(rejection("not-a-jwt")).not.toBe("accepted");
  });

  it("refreshes its keys when Keycloak rotates them", async () => {
    current = keyPair("key-2");
    const token = signJwt(claims(), current.privateKey, "key-2");
    expect(rejection(token)).not.toBe("accepted");
    await vi.waitFor(() => expect(issuer.verify(token).sub).toBe("8d4f-anna"));
  });

  it("reads the issuer of a token without trusting it", () => {
    expect(peekIssuer(signJwt(claims(), current.privateKey, "key-2"))).toBe(ISSUER);
    expect(peekIssuer("garbage")).toBeUndefined();
  });
});
