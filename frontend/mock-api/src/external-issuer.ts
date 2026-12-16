import { createPublicKey, verify as verifySignature, type JsonWebKeyInput, type KeyObject } from "node:crypto";
import type { Role } from "@shop/shared";
import { API_AUDIENCE, type TokenClaims } from "./oidc.ts";
import { ProblemError } from "./problem.ts";

/**
 * Trusts access tokens from a real identity provider (local Keycloak), so the frontends can sign in
 * there while the mock still stands in for the services. Checks what the Spring resource servers will:
 * RS256 signature against the provider's JWKS, issuer, the `shop-api` audience and expiry.
 */

type FetchLike = typeof fetch;

const KNOWN_ROLES: readonly Role[] = ["customer", "admin", "warehouse"];

type Jwk = JsonWebKeyInput["key"] & { kty?: string; kid?: string; use?: string; alg?: string };

interface Jwks {
  keys: Jwk[];
}

const decodePart = (part: string): Record<string, unknown> =>
  JSON.parse(Buffer.from(part, "base64url").toString("utf8")) as Record<string, unknown>;

const unauthorized = (detail: string) => new ProblemError(401, "Unauthorized", detail);

/** The `iss` claim of a JWT, without verifying it, to pick the right verifier. */
export const peekIssuer = (token: string): string | undefined => {
  try {
    const iss = decodePart(token.split(".")[1] ?? "").iss;
    return typeof iss === "string" ? iss : undefined;
  } catch {
    return undefined;
  }
};

export const createExternalIssuer = (issuer: string, fetchImpl: FetchLike = fetch) => {
  let keys = new Map<string, KeyObject>();

  /** Loads the signing keys. Call at start-up; it is called again when a token names an unknown key. */
  const refreshKeys = async (): Promise<void> => {
    const discovery = (await (await fetchImpl(`${issuer}/.well-known/openid-configuration`)).json()) as { jwks_uri: string };
    const jwks = (await (await fetchImpl(discovery.jwks_uri)).json()) as Jwks;
    keys = new Map(
      jwks.keys
        .filter((key) => key.kty === "RSA" && key.kid && (key.use ?? "sig") === "sig" && (key.alg ?? "RS256") === "RS256")
        .map((key) => [key.kid!, createPublicKey({ key, format: "jwk" })]),
    );
  };

  const verify = (token: string): TokenClaims => {
    const [headerPart, payloadPart, signaturePart] = token.split(".");
    if (!headerPart || !payloadPart || !signaturePart) throw unauthorized("Malformed token");
    const header = decodePart(headerPart);
    if (header.alg !== "RS256") throw unauthorized("Unsupported token algorithm");
    const key = keys.get(String(header.kid));
    if (!key) {
      void refreshKeys().catch(() => undefined); // key rotation: the next request can succeed
      throw unauthorized("Unknown signing key");
    }
    const signed = Buffer.from(`${headerPart}.${payloadPart}`);
    if (!verifySignature("RSA-SHA256", signed, key, Buffer.from(signaturePart, "base64url"))) {
      throw unauthorized("Invalid token signature");
    }
    const claims = decodePart(payloadPart);
    const audience = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
    if (claims.iss !== issuer || !audience.includes(API_AUDIENCE)) throw unauthorized("Wrong issuer or audience");
    if (typeof claims.exp !== "number" || claims.exp * 1000 <= Date.now()) throw unauthorized("Token expired");
    const roles = Array.isArray(claims.roles) ? KNOWN_ROLES.filter((role) => (claims.roles as unknown[]).includes(role)) : [];
    return {
      iss: issuer,
      sub: String(claims.sub ?? ""),
      aud: API_AUDIENCE,
      exp: claims.exp,
      iat: Number(claims.iat ?? 0),
      azp: String(claims.azp ?? ""),
      scope: String(claims.scope ?? ""),
      roles,
      ...(typeof claims.email === "string" ? { email: claims.email } : {}),
      ...(typeof claims.name === "string" ? { name: claims.name } : {}),
    };
  };

  return { issuer, refreshKeys, verify };
};

export type ExternalIssuer = ReturnType<typeof createExternalIssuer>;
