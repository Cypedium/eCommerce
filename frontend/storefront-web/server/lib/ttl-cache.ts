/**
 * In-memory cache for data that is the same for every visitor, such as the catalog. Each pod keeps its own copy,
 * which is fine for short lifetimes.
 *
 * - A fresh entry (younger than `ttlMs`) is returned as it is.
 * - A stale entry (younger than `ttlMs + staleMs`) is returned at once and reloaded in the background.
 * - Concurrent misses for one key share one load.
 * - Failures, `null` and `undefined` are never stored, so unknown keys cannot fill the cache.
 * - At most `maxEntries` keys are kept; the least recently stored is evicted first.
 */
export interface TtlCacheOptions {
  ttlMs: number;
  staleMs: number;
  maxEntries: number;
  now?: () => number;
}

interface Entry<T> {
  value: T;
  storedAt: number;
}

export const createTtlCache = <T>({ ttlMs, staleMs, maxEntries, now = Date.now }: TtlCacheOptions) => {
  const entries = new Map<string, Entry<T>>();
  const loading = new Map<string, Promise<T>>();

  const store = (key: string, value: T) => {
    entries.delete(key);
    entries.set(key, { value, storedAt: now() });
    if (entries.size > maxEntries) entries.delete(entries.keys().next().value!);
  };

  const load = (key: string, loader: () => Promise<T>): Promise<T> => {
    const inFlight = loading.get(key);
    if (inFlight) return inFlight;
    const promise = loader()
      .then((value) => {
        if (value !== null && value !== undefined) store(key, value);
        return value;
      })
      .finally(() => loading.delete(key));
    loading.set(key, promise);
    return promise;
  };

  const get = async (key: string, loader: () => Promise<T>): Promise<T> => {
    const entry = entries.get(key);
    const age = entry ? now() - entry.storedAt : Number.POSITIVE_INFINITY;
    if (entry && age < ttlMs) return entry.value;
    if (entry && age < ttlMs + staleMs) {
      // Serve the stale value; if the reload fails, the next request tries again.
      load(key, loader).catch(() => undefined);
      return entry.value;
    }
    return load(key, loader);
  };

  return { get, clear: () => entries.clear(), size: () => entries.size };
};
