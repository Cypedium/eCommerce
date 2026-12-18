import type { SessionUser } from "@shop/shared";
import { createError, type H3Event } from "h3";
import { createBackend, type Backend } from "../lib/backend";
import { BackendError } from "../lib/errors";
import { fetchDiscovery, refreshTokenSet, type OidcClientConfig, type TokenSet } from "../lib/oidc";
import { loadSession, saveSession, storedTokens, type LoadedSession } from "./session";

/** Tokens are renewed this long before they expire. */
export const REFRESH_MARGIN_MS = 30_000;

/** Refreshes in progress, by session ID: parallel requests from one browser share one refresh. */
const refreshing = new Map<string, Promise<TokenSet | null>>();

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

export const backendFor = (event: H3Event, accessToken: string): Backend => {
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

interface SignedInMemo {
  session: LoadedSession;
  result: SignedIn | null;
}

/**
 * The signed-in user with a fresh access token, refreshing it when it is about to expire. Remembered for the rest of
 * the request, so handlers can ask more than once; a sign-in, sign-out or new session in between is noticed.
 */
export const getSignedIn = async (event: H3Event): Promise<SignedIn | null> => {
  const memo = event.context.shopSignedIn as SignedInMemo | undefined;
  if (
    memo &&
    memo.session === event.context.shopSession &&
    memo.session.record.tokens?.accessToken === memo.result?.accessToken
  ) {
    return memo.result;
  }
  const result = await resolveSignedIn(event);
  event.context.shopSignedIn = { session: await loadSession(event), result } satisfies SignedInMemo;
  return result;
};

const resolveSignedIn = async (event: H3Event): Promise<SignedIn | null> => {
  const session = await loadSession(event);
  const { user, tokens } = session.record;
  if (!user || !tokens) return null;
  if (tokens.expiresAt - Date.now() > REFRESH_MARGIN_MS) return { user, accessToken: tokens.accessToken, session };
  const refreshed = await refreshOnce(event, session, tokens);
  if (!refreshed) {
    await signOutLocally(session);
    return null;
  }
  // Every request holds its own copy of the record; keep this one current too.
  session.record.tokens = refreshed;
  return { user, accessToken: refreshed.accessToken, session };
};

/**
 * Refreshes the session's tokens once for all parallel requests of that session. The identity provider may rotate
 * refresh tokens, so a second refresh with the same token would fail and sign the shopper out. Requests that overlap
 * share the refresh in progress; a request that loaded the session before another one finished refreshing picks up
 * the stored tokens instead. Gives null when the refresh is refused or impossible.
 */
const refreshOnce = (event: H3Event, session: LoadedSession, tokens: TokenSet): Promise<TokenSet | null> => {
  const inFlight = refreshing.get(session.id);
  if (inFlight) return inFlight;
  const refresh = async (): Promise<TokenSet | null> => {
    const latest = await storedTokens(session);
    if (latest && latest.accessToken !== tokens.accessToken) return latest;
    if (!tokens.refreshToken) return null;
    try {
      const config = oidcConfig(event);
      const refreshed = await refreshTokenSet(await fetchDiscovery(config.issuer), config, tokens.refreshToken);
      session.record.tokens = { ...refreshed, idToken: refreshed.idToken ?? tokens.idToken };
      await saveSession(session);
      return session.record.tokens;
    } catch {
      return null;
    }
  };
  const promise = refresh().finally(() => refreshing.delete(session.id));
  refreshing.set(session.id, promise);
  return promise;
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

/** An RFC 7807 failure from the platform as an H3 error the pages can show. */
export const toH3Error = (error: BackendError) =>
  createError({ statusCode: error.status, statusMessage: error.problem.title, data: error.problem });

/**
 * Runs a call made with the shopper's token. A 401 means the platform no longer accepts it, so the shopper is signed
 * out locally. Catalog reads use `callCatalog` instead.
 */
export const callBackend = async <T>(event: H3Event, call: () => Promise<T>): Promise<T> => {
  try {
    return await call();
  } catch (error) {
    if (!(error instanceof BackendError)) throw error;
    if (error.status === 401) await signOutLocally(await loadSession(event));
    throw toH3Error(error);
  }
};
