import { defineEventHandler, getQuery, sendRedirect } from "h3";
import { buildAuthorizeUrl, fetchDiscovery } from "../../lib/oidc";
import { createPkcePair, randomToken } from "../../lib/pkce";
import { safeReturnTo } from "../../lib/redirects";

export default defineEventHandler(async (event) => {
  const config = oidcConfig(event);
  const discovery = await fetchDiscovery(config.issuer);
  const { verifier, challenge } = createPkcePair();
  const state = randomToken();
  const nonce = randomToken();

  const session = await loadSession(event);
  session.record.login = {
    state,
    nonce,
    codeVerifier: verifier,
    returnTo: safeReturnTo(getQuery(event).returnTo),
    startedAt: Date.now(),
  };
  await saveSession(session);
  return sendRedirect(event, buildAuthorizeUrl(discovery, config, { state, nonce, codeChallenge: challenge }), 302);
});
