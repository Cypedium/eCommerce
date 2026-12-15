import type { SessionUser } from "@shop/shared";
import { createError, type H3Event } from "h3";
import { createBackend, type Backend } from "../lib/backend";
import { BackendError } from "../lib/errors";
import {
  clientCredentialsToken,
  fetchDiscovery,
  refreshTokenSet,
  type OidcClientConfig,
  type TokenSet,
} from "../lib/oidc";
import { loadSession, saveSession, type LoadedSession } from "./session";

const REFRESH_MARGIN_MS = 30_000;
const CATALOG_SCOPE = "catalog.read";

let serviceToken: TokenSet | undefined;

export const oidcConfig = (event: H3Event): OidcClientConfig => {
  const config = useRuntimeConfig(event);
  return {
    issuer: config.oidcIssuer,
    clientId: config.oidcClientId,
    clientSecret: config.oidcClientSecret,
    scope: config.oidcScope,
    redirectUri: `${config.public.siteUrl}/auth/callback`,
  };
};

const backendFor = (event: H3Event, accessToken: string): Backend => {
  const config = useRuntimeConfig(event);
  return createBackend({ apiBaseUrl: config.apiBaseUrl, catalogGraphqlUrl: config.catalogGraphqlUrl }, accessToken);
};

export interface SignedIn {
  user: SessionUser;
  accessToken: string;
  session: LoadedSession;
}

const signOutLocally = async (session: LoadedSession): Promise<void> => {
  session.record.user = undefined;
  session.record.tokens = undefined;
  await saveSession(session);
};

/** The signed-in user with a fresh access token, refreshing it when it is about to expire. */
export const getSignedIn = async (event: H3Event): Promise<SignedIn | null> => {
  const session = await loadSession(event);
  const { user, tokens } = session.record;
  if (!user || !tokens) return null;
  if (tokens.expiresAt - Date.now() > REFRESH_MARGIN_MS) return { user, accessToken: tokens.accessToken, session };
  if (!tokens.refreshToken) {
    await signOutLocally(session);
    return null;
  }
  try {
    const config = oidcConfig(event);
    const refreshed = await refreshTokenSet(await fetchDiscovery(config.issuer), config, tokens.refreshToken);
    session.record.tokens = { ...refreshed, idToken: refreshed.idToken ?? tokens.idToken };
    await saveSession(session);
    return { user, accessToken: refreshed.accessToken, session };
  } catch {
    await signOutLocally(session);
    return null;
  }
};

/** Requires a signed-in shopper: 401 when signed out, 403 for staff accounts. */
export const requireCustomer = async (event: H3Event): Promise<SignedIn & { backend: Backend }> => {
  const signedIn = await getSignedIn(event);
  if (!signedIn) throw createError({ statusCode: 401, statusMessage: "Sign in to continue" });
  if (!signedIn.user.roles.includes("customer")) {
    throw createError({ statusCode: 403, statusMessage: "This account is not a shopper account" });
  }
  return { ...signedIn, backend: backendFor(event, signedIn.accessToken) };
};

/**
 * Catalog reads: the shopper's token when signed in, otherwise the BFF's own
 * client-credentials token, so every call to the platform is authenticated.
 */
export const catalogBackend = async (event: H3Event): Promise<Backend> => {
  const signedIn = await getSignedIn(event);
  if (signedIn) return backendFor(event, signedIn.accessToken);
  if (!serviceToken || serviceToken.expiresAt - Date.now() < REFRESH_MARGIN_MS) {
    const config = oidcConfig(event);
    serviceToken = await clientCredentialsToken(await fetchDiscovery(config.issuer), config, CATALOG_SCOPE);
  }
  return backendFor(event, serviceToken.accessToken);
};

/** Runs a backend call and turns RFC 7807 failures into H3 errors the pages can show. */
export const callBackend = async <T>(event: H3Event, call: () => Promise<T>): Promise<T> => {
  try {
    return await call();
  } catch (error) {
    if (!(error instanceof BackendError)) throw error;
    if (error.status === 401) {
      serviceToken = undefined;
      await signOutLocally(await loadSession(event));
    }
    throw createError({ statusCode: error.status, statusMessage: error.problem.title, data: error.problem });
  }
};
