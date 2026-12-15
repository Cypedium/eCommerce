import type { Role, SessionUser } from "@shop/shared";

/**
 * OIDC client for the Nuxt BFF (confidential client, Authorization Code + PKCE).
 * Works with Keycloak locally / in CI, Entra External ID in Azure, and the local mock-api.
 */

export interface OidcClientConfig {
  issuer: string;
  clientId: string;
  clientSecret: string;
  scope: string;
  redirectUri: string;
}

export interface Discovery {
  issuer: string;
  authorization_endpoint: string;
  token_endpoint: string;
  end_session_endpoint?: string;
}

export interface TokenSet {
  accessToken: string;
  refreshToken?: string;
  idToken?: string;
  /** Epoch milliseconds. */
  expiresAt: number;
}

interface TokenResponse {
  access_token: string;
  refresh_token?: string;
  id_token?: string;
  expires_in?: number;
}

type FetchLike = typeof fetch;

const KNOWN_ROLES: readonly Role[] = ["customer", "admin", "warehouse"];
const DEFAULT_TOKEN_TTL_S = 300;

const discoveryCache = new Map<string, Discovery>();

export const fetchDiscovery = async (issuer: string, fetchImpl: FetchLike = fetch): Promise<Discovery> => {
  const cached = discoveryCache.get(issuer);
  if (cached) return cached;
  const response = await fetchImpl(`${issuer}/.well-known/openid-configuration`);
  if (!response.ok) throw new Error(`OIDC discovery failed with ${response.status}`);
  const discovery = (await response.json()) as Discovery;
  discoveryCache.set(issuer, discovery);
  return discovery;
};

export const buildAuthorizeUrl = (
  discovery: Discovery,
  config: OidcClientConfig,
  params: { state: string; nonce: string; codeChallenge: string },
): string => {
  const url = new URL(discovery.authorization_endpoint);
  url.search = new URLSearchParams({
    response_type: "code",
    client_id: config.clientId,
    redirect_uri: config.redirectUri,
    scope: config.scope,
    state: params.state,
    nonce: params.nonce,
    code_challenge: params.codeChallenge,
    code_challenge_method: "S256",
  }).toString();
  return url.toString();
};

export const buildLogoutUrl = (discovery: Discovery, idToken: string | undefined, postLogoutRedirectUri: string): string | null => {
  if (!discovery.end_session_endpoint) return null;
  const url = new URL(discovery.end_session_endpoint);
  url.searchParams.set("post_logout_redirect_uri", postLogoutRedirectUri);
  if (idToken) url.searchParams.set("id_token_hint", idToken);
  return url.toString();
};

const toTokenSet = (body: TokenResponse, now: number, previousRefresh?: string): TokenSet => ({
  accessToken: body.access_token,
  refreshToken: body.refresh_token ?? previousRefresh,
  idToken: body.id_token,
  expiresAt: now + (body.expires_in ?? DEFAULT_TOKEN_TTL_S) * 1000,
});

const postToken = async (
  discovery: Discovery,
  config: OidcClientConfig,
  form: Record<string, string>,
  fetchImpl: FetchLike,
): Promise<TokenResponse> => {
  const response = await fetchImpl(discovery.token_endpoint, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ ...form, client_id: config.clientId, client_secret: config.clientSecret }),
  });
  if (!response.ok) throw new Error(`Token request (${form.grant_type}) failed with ${response.status}`);
  return (await response.json()) as TokenResponse;
};

export const exchangeCode = async (
  discovery: Discovery,
  config: OidcClientConfig,
  code: string,
  codeVerifier: string,
  fetchImpl: FetchLike = fetch,
  now = Date.now(),
): Promise<TokenSet> =>
  toTokenSet(
    await postToken(
      discovery,
      config,
      { grant_type: "authorization_code", code, redirect_uri: config.redirectUri, code_verifier: codeVerifier },
      fetchImpl,
    ),
    now,
  );

export const refreshTokenSet = async (
  discovery: Discovery,
  config: OidcClientConfig,
  refreshToken: string,
  fetchImpl: FetchLike = fetch,
  now = Date.now(),
): Promise<TokenSet> =>
  toTokenSet(
    await postToken(discovery, config, { grant_type: "refresh_token", refresh_token: refreshToken }, fetchImpl),
    now,
    refreshToken,
  );

export const clientCredentialsToken = async (
  discovery: Discovery,
  config: OidcClientConfig,
  scope: string,
  fetchImpl: FetchLike = fetch,
  now = Date.now(),
): Promise<TokenSet> =>
  toTokenSet(await postToken(discovery, config, { grant_type: "client_credentials", scope }, fetchImpl), now);

export const decodeJwtClaims = (token: string): Record<string, unknown> => {
  const payload = token.split(".")[1];
  if (!payload) throw new Error("Malformed JWT");
  return JSON.parse(Buffer.from(payload, "base64url").toString("utf8")) as Record<string, unknown>;
};

/**
 * Checks the ID token claims. The token came straight from the token endpoint over TLS, so the
 * issuer is authenticated by TLS (OIDC Core 3.1.3.7, item 6) and the signature check is skipped.
 */
export const validateIdTokenClaims = (
  claims: Record<string, unknown>,
  expected: { issuer: string; clientId: string; nonce: string },
  now = Date.now(),
): void => {
  if (claims.iss !== expected.issuer) throw new Error("ID token issuer mismatch");
  const audience = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
  if (!audience.includes(expected.clientId)) throw new Error("ID token audience mismatch");
  if (claims.nonce !== expected.nonce) throw new Error("ID token nonce mismatch");
  if (typeof claims.exp !== "number" || claims.exp * 1000 <= now) throw new Error("ID token expired");
};

/** Reads roles from Entra (`roles`) or Keycloak (`realm_access.roles`) claims. */
export const rolesFromClaims = (claims: Record<string, unknown>): Role[] => {
  const realmAccess = claims.realm_access as { roles?: unknown } | undefined;
  const raw = [
    ...(Array.isArray(claims.roles) ? claims.roles : []),
    ...(Array.isArray(realmAccess?.roles) ? realmAccess.roles : []),
  ];
  return KNOWN_ROLES.filter((role) => raw.includes(role));
};

export const userFromClaims = (claims: Record<string, unknown>): SessionUser => ({
  sub: String(claims.sub ?? ""),
  email: String(claims.email ?? ""),
  name: String(claims.name ?? claims.preferred_username ?? claims.email ?? ""),
  roles: rolesFromClaims(claims),
});
