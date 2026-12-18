import type { SessionUser } from "@shop/shared";
import { clearSession, createError, useSession, type H3Event } from "h3";
import type { GuestCartLine } from "../lib/guest-cart";
import type { TokenSet } from "../lib/oidc";
import { randomToken } from "../lib/pkce";

/**
 * BFF session. The browser holds only an HttpOnly, sealed cookie with a session ID.
 * Tokens and the guest cart stay server-side in Nitro storage (memory locally, Redis in the cluster).
 */

export interface PendingLogin {
  state: string;
  nonce: string;
  codeVerifier: string;
  returnTo: string;
  startedAt: number;
}

export interface SessionRecord {
  user?: SessionUser;
  tokens?: TokenSet;
  guestCart: GuestCartLine[];
  login?: PendingLogin;
}

export interface LoadedSession {
  id: string;
  record: SessionRecord;
}

const COOKIE_NAME = "shop_session";
const SESSION_MAX_AGE_S = 60 * 60 * 24 * 7;
const MIN_PASSWORD_LENGTH = 32;
const STORAGE = "sessions";

const sessionConfig = (event: H3Event) => {
  const config = useRuntimeConfig(event);
  if (config.sessionPassword.length < MIN_PASSWORD_LENGTH) {
    throw createError({ statusCode: 500, statusMessage: "NUXT_SESSION_PASSWORD must be at least 32 characters" });
  }
  return {
    name: COOKIE_NAME,
    password: config.sessionPassword,
    maxAge: SESSION_MAX_AGE_S,
    cookie: { httpOnly: true, sameSite: "lax" as const, secure: config.sessionCookieSecure, path: "/" },
  };
};

/** The sealed cookie carries only `rid`, the key of the server-side record. */
interface CookieData {
  rid?: string;
}

export const loadSession = async (event: H3Event): Promise<LoadedSession> => {
  const cached = event.context.shopSession as LoadedSession | undefined;
  if (cached) return cached;
  const session = await useSession<CookieData>(event, sessionConfig(event));
  let id = session.data.rid;
  if (!id) {
    id = randomToken();
    await session.update({ rid: id });
  }
  const record = (await useStorage<SessionRecord>(STORAGE).getItem(id)) ?? { guestCart: [] };
  const loaded = { id, record };
  event.context.shopSession = loaded;
  return loaded;
};

export const saveSession = async (session: LoadedSession): Promise<void> => {
  await useStorage<SessionRecord>(STORAGE).setItem(session.id, session.record, { ttl: SESSION_MAX_AGE_S });
};

/** The tokens currently stored for the session, which another request may have refreshed since this one loaded it. */
export const storedTokens = async (session: LoadedSession): Promise<TokenSet | undefined> =>
  (await useStorage<SessionRecord>(STORAGE).getItem(session.id))?.tokens;

/** Moves the record to a new key after sign-in, so a session ID planted before sign-in is worthless (session fixation). */
export const rotateSession = async (event: H3Event, record: SessionRecord): Promise<LoadedSession> => {
  const current = await loadSession(event);
  await useStorage(STORAGE).removeItem(current.id);
  const id = randomToken();
  const session = await useSession<CookieData>(event, sessionConfig(event));
  await session.update({ rid: id });
  const rotated = { id, record };
  await saveSession(rotated);
  event.context.shopSession = rotated;
  return rotated;
};

/** Deletes the server-side record and the cookie. */
export const destroySession = async (event: H3Event): Promise<void> => {
  const { id } = await loadSession(event);
  await useStorage(STORAGE).removeItem(id);
  await clearSession(event, sessionConfig(event));
  event.context.shopSession = undefined;
};
