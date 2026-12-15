import { defineEventHandler, sendRedirect } from "h3";
import { buildLogoutUrl, fetchDiscovery } from "../../lib/oidc";

export default defineEventHandler(async (event) => {
  const { record } = await loadSession(event);
  const idToken = record.tokens?.idToken;
  await destroySession(event);
  const config = oidcConfig(event);
  const home = `${useRuntimeConfig(event).public.siteUrl}/`;
  const logoutUrl = buildLogoutUrl(await fetchDiscovery(config.issuer), idToken, home);
  return sendRedirect(event, logoutUrl ?? "/", 303);
});
