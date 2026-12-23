import { createError, defineEventHandler, getQuery, sendRedirect } from "h3";
import { createBackend } from "../../lib/backend";
import { decodeJwtClaims, exchangeCode, fetchDiscovery, userFromClaims, validateIdTokenClaims } from "../../lib/oidc";
import { belongsInAdminWeb, postLoginRedirect } from "../../lib/redirects";

const LOGIN_TIMEOUT_MS = 10 * 60 * 1000;

export default defineEventHandler(async (event) => {
  const query = getQuery(event);
  const session = await loadSession(event);
  const login = session.record.login;
  session.record.login = undefined;
  await saveSession(session);

  const valid =
    login &&
    typeof query.code === "string" &&
    query.state === login.state &&
    Date.now() - login.startedAt < LOGIN_TIMEOUT_MS;
  if (!valid || query.error) {
    throw createError({ statusCode: 400, statusMessage: "Sign-in failed or expired. Please try again." });
  }

  const config = oidcConfig(event);
  const discovery = await fetchDiscovery(config.issuer);
  const tokens = await exchangeCode(discovery, config, query.code as string, login.codeVerifier);
  if (!tokens.idToken) throw createError({ statusCode: 502, statusMessage: "The identity provider returned no ID token" });
  const claims = decodeJwtClaims(tokens.idToken);
  validateIdTokenClaims(claims, { issuer: discovery.issuer, clientId: config.clientId, nonce: login.nonce });
  const user = userFromClaims(claims);

  // New session ID after sign-in, against session fixation. The guest cart moves into the shopper's cart.
  const guestCart = session.record.guestCart;
  const runtime = useRuntimeConfig(event);
  if (belongsInAdminWeb(user.roles)) {
    // Handed on to admin-web. The shop keeps no tokens for them, so signing out there leaves the shop signed out too.
    await rotateSession(event, { guestCart });
    return sendRedirect(event, postLoginRedirect(user.roles, login.returnTo, runtime.adminWebUrl), 302);
  }
  await rotateSession(event, { user, tokens, guestCart: [] });

  if (user.roles.includes("customer") && guestCart.length > 0) {
    const backend = createBackend(
      { apiBaseUrl: runtime.apiBaseUrl, catalogGraphqlUrl: runtime.catalogGraphqlUrl },
      tokens.accessToken,
    );
    // A product removed from the catalog since it was added should not block sign-in.
    await Promise.allSettled(guestCart.map((line) => backend.addCartItem(line.productId, line.quantity)));
  }

  return sendRedirect(event, postLoginRedirect(user.roles, login.returnTo, runtime.adminWebUrl), 302);
});
