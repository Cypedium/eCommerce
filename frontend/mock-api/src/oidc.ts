import { createHash, createHmac, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import type { Role } from "@shop/shared";
import { ProblemError } from "./problem.ts";
import { MOCK_USERS } from "./seed.ts";

/**
 * Minimal OIDC provider for local development (stands in for Keycloak / Entra External ID).
 * Authorization Code + PKCE, refresh tokens and client credentials. Tokens are HS256 JWTs signed
 * with a key generated at startup, so they stop working when the process restarts.
 */

const ACCESS_TOKEN_TTL_S = 15 * 60;
const CODE_TTL_MS = 60 * 1000;
export const API_AUDIENCE = "shop-api";

export interface TokenClaims {
  iss: string;
  sub: string;
  aud: string;
  exp: number;
  iat: number;
  azp: string;
  scope: string;
  roles: Role[];
  email?: string;
  name?: string;
  nonce?: string;
}

type MockUser = (typeof MOCK_USERS)[number];

interface PendingCode {
  user: MockUser;
  clientId: string;
  redirectUri: string;
  codeChallenge?: string;
  nonce?: string;
  scope: string;
  expiresAt: number;
}

const base64url = (input: Buffer | string): string => Buffer.from(input).toString("base64url");

const LOCAL_REDIRECT = /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?\//;

export const isLocalUrl = (value: string): boolean => LOCAL_REDIRECT.test(value);

export const createOidc = (issuer: string) => {
  const signingKey = randomBytes(32);
  const codes = new Map<string, PendingCode>();
  const refreshTokens = new Map<string, { user: MockUser; clientId: string; scope: string }>();
  const ssoSessions = new Map<string, MockUser>();

  const sign = (claims: Record<string, unknown>): string => {
    const header = base64url(JSON.stringify({ alg: "HS256", typ: "JWT" }));
    const payload = base64url(JSON.stringify(claims));
    const signature = createHmac("sha256", signingKey).update(`${header}.${payload}`).digest("base64url");
    return `${header}.${payload}.${signature}`;
  };

  const verify = (token: string): TokenClaims => {
    const [header, payload, signature] = token.split(".");
    if (!header || !payload || !signature) throw new ProblemError(401, "Unauthorized", "Malformed token");
    const expected = createHmac("sha256", signingKey).update(`${header}.${payload}`).digest();
    const actual = Buffer.from(signature, "base64url");
    if (actual.length !== expected.length || !timingSafeEqual(actual, expected)) {
      throw new ProblemError(401, "Unauthorized", "Invalid token signature");
    }
    const claims = JSON.parse(Buffer.from(payload, "base64url").toString()) as TokenClaims;
    if (claims.iss !== issuer || claims.aud !== API_AUDIENCE) throw new ProblemError(401, "Unauthorized", "Wrong issuer or audience");
    if (claims.exp * 1000 <= Date.now()) throw new ProblemError(401, "Unauthorized", "Token expired");
    return claims;
  };

  const issueTokens = (user: MockUser, clientId: string, scope: string, nonce?: string) => {
    const iat = Math.floor(Date.now() / 1000);
    const exp = iat + ACCESS_TOKEN_TTL_S;
    const identity = { sub: user.sub, email: user.email, name: user.name, roles: [...user.roles] };
    const accessToken = sign({ iss: issuer, aud: API_AUDIENCE, azp: clientId, iat, exp, scope, ...identity });
    const idToken = sign({ iss: issuer, aud: clientId, iat, exp, ...(nonce ? { nonce } : {}), ...identity });
    const refreshToken = randomBytes(32).toString("base64url");
    refreshTokens.set(refreshToken, { user, clientId, scope });
    return {
      access_token: accessToken,
      id_token: idToken,
      refresh_token: refreshToken,
      token_type: "Bearer",
      expires_in: ACCESS_TOKEN_TTL_S,
      scope,
    };
  };

  const findUser = (sub: string | undefined): MockUser | undefined => MOCK_USERS.find((user) => user.sub === sub);

  return {
    verify,

    discovery: () => ({
      issuer,
      authorization_endpoint: `${issuer}/authorize`,
      token_endpoint: `${issuer}/token`,
      userinfo_endpoint: `${issuer}/userinfo`,
      end_session_endpoint: `${issuer}/logout`,
      jwks_uri: `${issuer}/jwks`,
      response_types_supported: ["code"],
      grant_types_supported: ["authorization_code", "refresh_token", "client_credentials"],
      code_challenge_methods_supported: ["S256"],
      subject_types_supported: ["public"],
      id_token_signing_alg_values_supported: ["HS256"],
      scopes_supported: ["openid", "profile", "email", "offline_access"],
      token_endpoint_auth_methods_supported: ["client_secret_post", "client_secret_basic", "none"],
    }),

    users: () => MOCK_USERS,

    ssoUser: (sessionId: string | undefined): MockUser | undefined =>
      sessionId ? ssoSessions.get(sessionId) : undefined,

    startSso: (sub: string): { sessionId: string; user: MockUser } => {
      const user = findUser(sub);
      if (!user) throw new ProblemError(400, "Bad Request", "Unknown test user");
      const sessionId = randomUUID();
      ssoSessions.set(sessionId, user);
      return { sessionId, user };
    },

    endSso: (sessionId: string | undefined): void => {
      if (sessionId) ssoSessions.delete(sessionId);
    },

    /** Validates an authorize request and returns the redirect with a fresh code. */
    issueCode: (user: MockUser, params: URLSearchParams): string => {
      const redirectUri = params.get("redirect_uri") ?? "";
      const clientId = params.get("client_id") ?? "";
      if (!isLocalUrl(redirectUri)) throw new ProblemError(400, "Bad Request", "redirect_uri must be a localhost URL");
      if (params.get("response_type") !== "code") throw new ProblemError(400, "Bad Request", "Only response_type=code is supported");
      const challengeMethod = params.get("code_challenge_method");
      if (params.get("code_challenge") && challengeMethod !== "S256") {
        throw new ProblemError(400, "Bad Request", "Only S256 PKCE is supported");
      }
      const code = randomBytes(24).toString("base64url");
      codes.set(code, {
        user,
        clientId,
        redirectUri,
        codeChallenge: params.get("code_challenge") ?? undefined,
        nonce: params.get("nonce") ?? undefined,
        scope: params.get("scope") ?? "openid",
        expiresAt: Date.now() + CODE_TTL_MS,
      });
      const target = new URL(redirectUri);
      target.searchParams.set("code", code);
      const state = params.get("state");
      if (state) target.searchParams.set("state", state);
      return target.toString();
    },

    token: (form: URLSearchParams, basicAuth?: { clientId: string; clientSecret: string }) => {
      const clientId = basicAuth?.clientId ?? form.get("client_id") ?? "";
      const clientSecret = basicAuth?.clientSecret ?? form.get("client_secret") ?? "";
      const grantType = form.get("grant_type");
      const invalid = (description: string) =>
        new ProblemError(400, "invalid_grant", description);

      if (grantType === "authorization_code") {
        const code = form.get("code") ?? "";
        const pending = codes.get(code);
        codes.delete(code); // single use
        if (!pending || pending.expiresAt < Date.now()) throw invalid("Unknown or expired code");
        if (pending.clientId !== clientId || pending.redirectUri !== form.get("redirect_uri")) {
          throw invalid("client_id or redirect_uri does not match the authorize request");
        }
        if (pending.codeChallenge) {
          const verifier = form.get("code_verifier") ?? "";
          const challenge = createHash("sha256").update(verifier).digest("base64url");
          if (challenge !== pending.codeChallenge) throw invalid("PKCE verification failed");
        } else if (!clientSecret) {
          throw invalid("A public client must use PKCE");
        }
        return issueTokens(pending.user, clientId, pending.scope, pending.nonce);
      }

      if (grantType === "refresh_token") {
        const record = refreshTokens.get(form.get("refresh_token") ?? "");
        if (!record || record.clientId !== clientId) throw invalid("Unknown refresh token");
        refreshTokens.delete(form.get("refresh_token") ?? ""); // rotate
        return issueTokens(record.user, clientId, record.scope);
      }

      if (grantType === "client_credentials") {
        if (!clientId || !clientSecret) throw new ProblemError(401, "invalid_client", "Client credentials required");
        const iat = Math.floor(Date.now() / 1000);
        const exp = iat + ACCESS_TOKEN_TTL_S;
        const scope = form.get("scope") ?? "catalog.read";
        return {
          access_token: sign({ iss: issuer, aud: API_AUDIENCE, azp: clientId, sub: clientId, iat, exp, scope, roles: [] }),
          token_type: "Bearer",
          expires_in: ACCESS_TOKEN_TTL_S,
          scope,
        };
      }

      throw new ProblemError(400, "unsupported_grant_type", `Unsupported grant_type ${grantType ?? ""}`);
    },
  };
};

export type Oidc = ReturnType<typeof createOidc>;
