import type { H3Event } from "h3";
import type { Backend } from "../lib/backend";
import { BackendError } from "../lib/errors";
import { clientCredentialsToken, fetchDiscovery, type TokenSet } from "../lib/oidc";
import { createTtlCache } from "../lib/ttl-cache";
import { backendFor, oidcConfig, REFRESH_MARGIN_MS, toH3Error } from "./auth";

/**
 * Catalog reads. They always use the BFF's own client-credentials token, never the shopper's, because the catalog is the
 * same for everyone: that lets one cached answer serve every visitor.
 */

const CATALOG_SCOPE = "catalog.read";

/** Short enough that stock counts stay close to live; checkout checks stock again anyway. */
const CATALOG_TTL_MS = 30_000;
const CATALOG_STALE_MS = 5 * 60_000;
const CATALOG_MAX_ENTRIES = 500;

const cache = createTtlCache<unknown>({ ttlMs: CATALOG_TTL_MS, staleMs: CATALOG_STALE_MS, maxEntries: CATALOG_MAX_ENTRIES });

let serviceToken: TokenSet | undefined;
let serviceTokenRequest: Promise<TokenSet> | undefined;

/** Concurrent callers share one token request. */
const getServiceToken = async (event: H3Event): Promise<string> => {
  if (serviceToken && serviceToken.expiresAt - Date.now() > REFRESH_MARGIN_MS) return serviceToken.accessToken;
  serviceTokenRequest ??= (async () => {
    const config = oidcConfig(event);
    return clientCredentialsToken(await fetchDiscovery(config.issuer), config, CATALOG_SCOPE);
  })().finally(() => {
    serviceTokenRequest = undefined;
  });
  serviceToken = await serviceTokenRequest;
  return serviceToken.accessToken;
};

/**
 * Runs an uncached catalog call. A 401 means the BFF's token was revoked or rotated: it is dropped and the call is
 * retried once with a new one. The shopper's session is never touched.
 */
export const callCatalog = async <T>(event: H3Event, call: (catalog: Backend) => Promise<T>): Promise<T> => {
  for (let attempt = 1; ; attempt += 1) {
    try {
      return await call(backendFor(event, await getServiceToken(event)));
    } catch (error) {
      if (!(error instanceof BackendError)) throw error;
      if (error.status === 401 && attempt === 1) {
        serviceToken = undefined;
        continue;
      }
      throw toH3Error(error);
    }
  }
};

/** Runs a catalog call through the shared cache. `key` must identify the call and its arguments. */
export const readCatalog = <T>(event: H3Event, key: string, call: (catalog: Backend) => Promise<T>): Promise<T> =>
  cache.get(key, () => callCatalog(event, call)) as Promise<T>;

/** Empties the cache and drops the BFF's token. For tests. */
export const resetCatalog = (): void => {
  cache.clear();
  serviceToken = undefined;
};
